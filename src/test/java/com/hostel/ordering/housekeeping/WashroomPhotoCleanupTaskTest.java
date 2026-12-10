package com.hostel.ordering.housekeeping;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import com.mongodb.MongoClientSettings;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.model.GridFSFile;
import com.mongodb.client.result.DeleteResult;
import org.bson.BsonDocument;
import org.bson.BsonObjectId;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WashroomPhotoCleanupTaskTest {
    @Test
    @SuppressWarnings("unchecked")
    void cleanupDeletesOnlyPhotosOlderThanCutoff() {
        Instant cutoff = Instant.parse("2026-11-26T00:00:00Z");
        MongoDatabase database = mock(MongoDatabase.class);
        MongoCollection<GridFSFile> files = mock(MongoCollection.class, RETURNS_SELF);
        MongoCollection<BsonDocument> chunks = mock(MongoCollection.class, RETURNS_SELF);
        when(database.getCodecRegistry()).thenReturn(MongoClientSettings.getDefaultCodecRegistry());
        when(database.getCollection("washroom_photos.files", GridFSFile.class)).thenReturn(files);
        when(database.getCollection("washroom_photos.chunks", BsonDocument.class)).thenReturn(chunks);

        FindIterable<GridFSFile> expired = mock(FindIterable.class);
        Document filter = new Document("uploadDate", new Document("$lt", Date.from(cutoff)));
        when(files.find()).thenReturn(expired);
        when(expired.filter(filter)).thenReturn(expired);
        GridFSFile photo = mock(GridFSFile.class);
        BsonObjectId photoId = new BsonObjectId();
        when(photo.getId()).thenReturn(photoId);
        when(expired.iterator()).thenAnswer(call -> {
            MongoCursor<GridFSFile> cursor = mock(MongoCursor.class);
            when(cursor.hasNext()).thenReturn(true, false);
            when(cursor.next()).thenReturn(photo);
            return cursor;
        });
        when(files.deleteOne(any(BsonDocument.class))).thenReturn(DeleteResult.acknowledged(1L));

        var converter = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, new MongoMappingContext());
        converter.afterPropertiesSet();
        var factory = mock(MongoDatabaseFactory.class);
        when(factory.getMongoDatabase()).thenReturn(database);
        var mongo = mock(MongoTemplate.class);
        when(mongo.getMongoDatabaseFactory()).thenReturn(factory);
        when(mongo.getConverter()).thenReturn(converter);

        assertThat(new WashroomPhotoStore(mongo).deleteOlderThan(cutoff)).isEqualTo(1);

        verify(expired, times(2)).filter(filter);
        verify(files).deleteOne(new BsonDocument("_id", photoId));
        verify(chunks).deleteMany(new BsonDocument("files_id", photoId));
    }

    @Test
    void scheduledCleanupUsesFourteenDayCutoffAndIndiaTime() throws NoSuchMethodException {
        var store = mock(WashroomPhotoStore.class);
        var task = new WashroomPhotoCleanupTask(store);
        Instant before = Instant.now().minus(14, ChronoUnit.DAYS);
        task.cleanup();
        Instant after = Instant.now().minus(14, ChronoUnit.DAYS);

        var cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(store).deleteOlderThan(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before, after);
        var schedule = WashroomPhotoCleanupTask.class.getMethod("cleanup").getAnnotation(Scheduled.class);
        assertThat(schedule.cron()).isEqualTo("0 30 3 * * *");
        assertThat(schedule.zone()).isEqualTo("Asia/Kolkata");
    }
}
