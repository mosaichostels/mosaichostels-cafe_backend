package com.hostel.ordering.housekeeping;

import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

import com.hostel.ordering.service.CleaningListService.BedInput;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import static com.hostel.ordering.housekeeping.WashroomStatus.DONE;
import static com.hostel.ordering.housekeeping.WashroomStatus.OPEN;
import static com.hostel.ordering.housekeeping.WashroomStatus.VERIFIED;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

@Service
public class WashroomService {
    private final WashroomItemRepository repository;
    private final MongoTemplate mongo;
    private final WashroomPhotoStore photos;

    public WashroomService(WashroomItemRepository repository, MongoTemplate mongo, WashroomPhotoStore photos) {
        this.repository = repository;
        this.mongo = mongo;
        this.photos = photos;
    }

    public int ensureOpenItems(List<BedInput> beds, String by) {
        Set<String> seen = new HashSet<>();
        int created = 0;
        for (BedInput bed : beds) {
            var dorm = DormKey.of(bed.roomName());
            if (!seen.add(dorm.key()) || repository.existsByOpenKey(dorm.key())) {
                continue;
            }
            var item = new WashroomItem();
            item.setDormKey(dorm.key());
            item.setDormName(dorm.name());
            item.setOpenKey(dorm.key());
            item.setStatus(OPEN);
            item.setCreatedBy(by);
            item.setCreatedAt(System.currentTimeMillis());
            try {
                repository.insert(item);
                created++;
            } catch (DuplicateKeyException race) {
                // Another submit opened this dorm after the existence check.
            }
        }
        return created;
    }

    public WashroomItem markDone(String id, byte[] photo, String by) {
        WashroomItem current = findItem(id);
        if (current.getStatus() != OPEN) {
            throw new WashroomStateException(current);
        }

        String oldPhotoId = current.getPhotoId();
        String photoId = photos.store(photo, id);
        var update = new Update().set("status", DONE).set("doneBy", by)
                .set("doneAt", System.currentTimeMillis()).set("photoId", photoId).unset("rejectReason");
        if (oldPhotoId != null) {
            update.push("previousPhotoIds", oldPhotoId);
        }
        // Match the photo too in case the item was completed and rejected during this upload.
        WashroomItem result = modify(query(inState(id, OPEN).and("photoId").is(oldPhotoId)), update);
        if (result == null) {
            throw new WashroomStateException(findItem(id));
        }
        return result;
    }

    public WashroomItem verify(String id, String by) {
        var update = new Update().set("status", VERIFIED).set("verifiedBy", by)
                .set("verifiedAt", System.currentTimeMillis()).unset("openKey");
        return check(id, by, update);
    }

    public WashroomItem reject(String id, String reason, String by) {
        String trimmed = reason == null ? "" : reason.strip();
        if (trimmed.isEmpty() || trimmed.length() > 200) {
            throw new IllegalArgumentException("Rejection reason must be 1 to 200 characters");
        }
        var update = new Update().set("status", OPEN).set("rejectReason", trimmed)
                .set("rejectedBy", by).set("rejectedAt", System.currentTimeMillis());
        return check(id, by, update);
    }

    public void remove(String id) {
        Query neverDone = query(inState(id, OPEN).and("doneAt").is(null));
        if (mongo.findAndRemove(neverDone, WashroomItem.class) == null) {
            throw new WashroomStateException(findItem(id));
        }
    }

    public List<WashroomItem> listOpen() {
        return repository.findByStatusOrderByCreatedAtAsc(OPEN);
    }

    public List<WashroomItem> listAwaitingCheck() {
        return repository.findByStatusOrderByCreatedAtAsc(DONE);
    }

    private WashroomItem check(String id, String by, Update update) {
        WashroomItem result = modify(query(inState(id, DONE).and("doneBy").ne(by)), update);
        if (result != null) {
            return result;
        }
        WashroomItem current = findItem(id);
        if (current.getStatus() == DONE && Objects.equals(current.getDoneBy(), by)) {
            throw new WashroomSelfCheckException();
        }
        throw new WashroomStateException(current);
    }

    private WashroomItem modify(Query query, Update update) {
        return mongo.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true), WashroomItem.class);
    }

    private WashroomItem findItem(String id) {
        return repository.findById(id).orElseThrow(() -> new NoSuchElementException("Washroom item not found"));
    }

    private static Criteria inState(String id, WashroomStatus status) {
        return where("_id").is(id).and("status").is(status);
    }
}
