package com.hostel.ordering.housekeeping;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import com.mongodb.client.gridfs.model.GridFSFile;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.stereotype.Service;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

@Service
public class WashroomPhotoStore {
    public static final int MAX_BYTES = 1_048_576;
    private static final String BUCKET = "washroom_photos";

    private final GridFsTemplate gridFs;

    @Autowired
    public WashroomPhotoStore(MongoTemplate mongo) {
        this(new GridFsTemplate(mongo.getMongoDatabaseFactory(), mongo.getConverter(), BUCKET));
    }

    WashroomPhotoStore(GridFsTemplate gridFs) {
        this.gridFs = gridFs;
    }

    public record StoredPhoto(byte[] bytes, String contentType) {}

    public static class PhotoTooLargeException extends IllegalArgumentException {
        public PhotoTooLargeException() {
            super("Washroom photo must be at most 1 MB");
        }
    }

    public String store(byte[] bytes, String itemId) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("A washroom photo is required");
        }
        if (bytes.length > MAX_BYTES) {
            throw new PhotoTooLargeException();
        }
        String contentType = detectContentType(bytes);
        return gridFs.store(new ByteArrayInputStream(bytes), itemId, contentType,
                new Document("itemId", itemId)).toHexString();
    }

    public Optional<StoredPhoto> load(String photoId) {
        if (photoId == null || !ObjectId.isValid(photoId)) {
            return Optional.empty();
        }
        GridFSFile file = gridFs.findOne(query(where("_id").is(new ObjectId(photoId))));
        if (file == null) {
            return Optional.empty();
        }
        var resource = gridFs.getResource(file);
        try (var input = resource.getInputStream()) {
            return Optional.of(new StoredPhoto(input.readAllBytes(), resource.getContentType()));
        } catch (IOException ex) {
            throw new UncheckedIOException("Could not read washroom photo", ex);
        }
    }

    public int deleteOlderThan(Instant cutoff) {
        var expired = query(where("uploadDate").lt(Date.from(cutoff)));
        int count = 0;
        try (var files = gridFs.find(expired).iterator()) {
            while (files.hasNext()) {
                files.next();
                count++;
            }
        }
        if (count > 0) {
            gridFs.delete(expired);
        }
        return count;
    }

    private static String detectContentType(byte[] bytes) {
        if (bytes.length >= 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff) {
            return "image/jpeg";
        }
        if (bytes.length >= 4 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e
                && bytes[3] == 0x47) {
            return "image/png";
        }
        throw new IllegalArgumentException("Washroom photo must be JPEG or PNG");
    }
}
