package com.hostel.ordering.housekeeping;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import com.hostel.ordering.service.CleaningListService.BedInput;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import static com.hostel.ordering.housekeeping.WashroomStatus.DONE;
import static com.hostel.ordering.housekeeping.WashroomStatus.OPEN;
import static com.hostel.ordering.housekeeping.WashroomStatus.VERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WashroomServiceTest {
    private final WashroomItemRepository repository = mock(WashroomItemRepository.class);
    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final WashroomPhotoStore photos = mock(WashroomPhotoStore.class);
    private final WashroomService service = new WashroomService(repository, mongo, photos);

    @Test
    void submitCreatesOneItemPerDorm() {
        assertThat(service.ensureOpenItems(List.of(bed("204-1"), bed("204-2"), bed("2O3-1")), "admin"))
                .isEqualTo(2);

        var inserted = ArgumentCaptor.forClass(WashroomItem.class);
        verify(repository, times(2)).insert(inserted.capture());
        assertThat(inserted.getAllValues()).extracting(WashroomItem::getDormKey).containsExactly("204", "2O3");
        for (WashroomItem item : inserted.getAllValues()) {
            assertThat(item.getOpenKey()).isEqualTo(item.getDormKey());
            assertThat(item.getDormName()).isEqualTo("Room " + item.getDormKey());
            assertThat(item.getStatus()).isEqualTo(OPEN);
            assertThat(item.getCreatedBy()).isEqualTo("admin");
            assertThat(item.getCreatedAt()).isPositive();
        }
    }

    @Test
    void secondBedSameDormNoNewItem() {
        when(repository.existsByOpenKey("204")).thenReturn(false, true);
        assertThat(service.ensureOpenItems(List.of(bed("204-1")), "admin")).isEqualTo(1);
        assertThat(service.ensureOpenItems(List.of(bed("204-2")), "admin")).isZero();
        verify(repository).insert(any(WashroomItem.class));
    }

    @Test
    void doneItemCountsAsOpenSoNoNewItem() {
        when(repository.existsByOpenKey("204")).thenReturn(true);
        assertThat(service.ensureOpenItems(List.of(bed("204-2")), "admin")).isZero();
        verify(repository, never()).insert(any(WashroomItem.class));
    }

    @Test
    void verifiedDormGetsNewItemNextSubmit() {
        var verified = item(VERIFIED);
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class))).thenReturn(verified);
        assertThat(service.verify("item-1", "admin")).isSameAs(verified);
        assertThat(transitionFrom(DONE).get("$unset", Document.class)).containsKey("openKey");

        assertThat(service.ensureOpenItems(List.of(bed("204-2")), "admin")).isEqualTo(1);
        verify(repository).insert(any(WashroomItem.class));
    }

    @Test
    void unmappedRoomGetsOwnItem() {
        assertThat(service.ensureOpenItems(List.of(bed("101"), bed("Garden Room")), "admin")).isEqualTo(2);
        var inserted = ArgumentCaptor.forClass(WashroomItem.class);
        verify(repository, times(2)).insert(inserted.capture());
        assertThat(inserted.getAllValues()).extracting(WashroomItem::getDormKey)
                .containsExactly("101", "GARDEN ROOM");
    }

    @Test
    void uniqueIndexRaceIsCountedAsAlreadyOpen() {
        when(repository.insert(any(WashroomItem.class))).thenThrow(new DuplicateKeyException("openKey"));
        assertThat(service.ensureOpenItems(List.of(bed("204-1")), "admin")).isZero();
    }

    @Test
    void markDoneFromDoneThrowsState() {
        WashroomItem current = item(DONE);
        when(repository.findById("item-1")).thenReturn(Optional.of(current));
        assertThatThrownBy(() -> service.markDone("item-1", new byte[]{1}, "hk"))
                .isInstanceOfSatisfying(WashroomStateException.class, ex -> assertThat(ex.getCurrent()).isSameAs(current));
        verifyNoInteractions(photos, mongo);
    }

    @Test
    void verifyOwnWorkRefused() {
        var done = item(DONE);
        done.setDoneBy("admin");
        when(repository.findById("item-1")).thenReturn(Optional.of(done));

        assertThatThrownBy(() -> service.verify("item-1", "admin"))
                .isInstanceOf(WashroomSelfCheckException.class)
                .hasMessage("You cannot check a washroom you cleaned");
        assertCheckQueryExcludes("admin");
    }

    @Test
    void rejectOwnWorkRefused() {
        var done = item(DONE);
        done.setDoneBy("admin");
        when(repository.findById("item-1")).thenReturn(Optional.of(done));

        assertThatThrownBy(() -> service.reject("item-1", "Check the floor", "admin"))
                .isInstanceOf(WashroomSelfCheckException.class)
                .hasMessage("You cannot check a washroom you cleaned");
        assertCheckQueryExcludes("admin");
    }

    @Test
    void anotherAdminCanVerify() {
        var verified = item(VERIFIED);
        verified.setDoneBy("cleaner");
        verified.setVerifiedBy("admin");
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class))).thenReturn(verified);

        assertThat(service.verify("item-1", "admin")).isSameAs(verified);
        assertCheckQueryExcludes("admin");
        verifyNoInteractions(repository);
    }

    @Test
    void verifyTwiceSecondThrowsState() {
        var verified = item(VERIFIED);
        verified.setDoneBy("admin2");
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class))).thenReturn(verified, (WashroomItem) null);
        when(repository.findById("item-1")).thenReturn(Optional.of(verified));
        assertThat(service.verify("item-1", "admin")).isSameAs(verified);
        assertThatThrownBy(() -> service.verify("item-1", "admin2"))
                .isInstanceOfSatisfying(WashroomStateException.class, ex -> assertThat(ex.getCurrent()).isSameAs(verified));
    }

    @Test
    void rejectSetsOpenWithReasonAndKeepsPhotoInHistory() {
        var rejected = item(OPEN);
        rejected.setPhotoId("old-photo");
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class))).thenReturn(rejected);

        assertThat(service.reject("item-1", "  Check the floor  ", "admin")).isSameAs(rejected);
        var update = transitionFrom(DONE);
        var set = update.get("$set", Document.class);
        assertThat(set).containsEntry("status", OPEN).containsEntry("rejectReason", "Check the floor")
                .containsEntry("rejectedBy", "admin").containsKey("rejectedAt");
        assertThat(set).doesNotContainKeys("photoId", "openKey", "doneAt");
        assertThat(update).doesNotContainKey("$unset");
    }

    @Test
    void freshDonePreservesRejectedPhotoAndClearsReason() {
        var rejected = item(OPEN);
        rejected.setPhotoId("old-photo");
        when(repository.findById("item-1")).thenReturn(Optional.of(rejected));
        byte[] newPhoto = {1};
        when(photos.store(newPhoto, "item-1")).thenReturn("new-photo");
        var done = item(DONE);
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class))).thenReturn(done);

        assertThat(service.markDone("item-1", newPhoto, "hk")).isSameAs(done);
        var update = transitionFrom(OPEN);
        assertThat(update.get("$push", Document.class)).containsEntry("previousPhotoIds", "old-photo");
        assertThat(update.get("$set", Document.class)).containsEntry("status", DONE)
                .containsEntry("photoId", "new-photo").containsEntry("doneBy", "hk").containsKey("doneAt");
        assertThat(update.get("$unset", Document.class)).containsKey("rejectReason");
    }

    @Test
    void lostDoneRaceReportsCurrentItem() {
        var nowDone = item(DONE);
        when(repository.findById("item-1")).thenReturn(Optional.of(item(OPEN)), Optional.of(nowDone));
        assertThatThrownBy(() -> service.markDone("item-1", new byte[]{1}, "hk"))
                .isInstanceOfSatisfying(WashroomStateException.class, ex -> assertThat(ex.getCurrent()).isSameAs(nowDone));
    }

    @Test
    void removeAfterDoneRefused() {
        var previouslyDone = item(OPEN);
        previouslyDone.setDoneAt(1L);
        when(repository.findById("item-1")).thenReturn(Optional.of(previouslyDone));

        assertThatThrownBy(() -> service.remove("item-1"))
                .isInstanceOfSatisfying(WashroomStateException.class,
                        ex -> assertThat(ex.getCurrent()).isSameAs(previouslyDone));
        var query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndRemove(query.capture(), eq(WashroomItem.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("_id", "item-1")
                .containsEntry("status", OPEN).containsEntry("doneAt", null);
    }

    @Test
    void rejectsInvalidReasonsWithoutUpdatingItem() {
        for (String reason : new String[]{null, " ", "x".repeat(201)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.reject("item-1", reason, "admin"));
        }
        verifyNoInteractions(mongo);
    }

    @Test
    void unknownItemThrowsNotFound() {
        assertThatThrownBy(() -> service.verify("missing", "admin")).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void listsPendingCleaningAndPendingCheckByStatus() {
        var open = item(OPEN);
        var done = item(DONE);
        when(repository.findByStatusOrderByCreatedAtAsc(OPEN)).thenReturn(List.of(open));
        when(repository.findByStatusOrderByCreatedAtAsc(DONE)).thenReturn(List.of(done));

        assertThat(service.listOpen()).containsExactly(open);
        assertThat(service.listAwaitingCheck()).containsExactly(done);
    }

    private void assertCheckQueryExcludes(String by) {
        var query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(query.capture(), any(Update.class), any(FindAndModifyOptions.class),
                eq(WashroomItem.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("_id", "item-1")
                .containsEntry("status", DONE).containsEntry("doneBy", new Document("$ne", by));
    }

    private Document transitionFrom(WashroomStatus status) {
        var query = ArgumentCaptor.forClass(Query.class);
        var update = ArgumentCaptor.forClass(Update.class);
        var options = ArgumentCaptor.forClass(FindAndModifyOptions.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), options.capture(), eq(WashroomItem.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("_id", "item-1").containsEntry("status", status);
        assertThat(options.getValue().isReturnNew()).isTrue();
        return update.getValue().getUpdateObject();
    }

    private static BedInput bed(String name) {
        return new BedInput("1", "2", name);
    }

    private static WashroomItem item(WashroomStatus status) {
        var item = new WashroomItem();
        item.setId("item-1");
        item.setDormKey("204");
        item.setStatus(status);
        return item;
    }
}
