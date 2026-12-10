package com.hostel.ordering.housekeeping;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicReference;

import com.mongodb.client.gridfs.model.GridFSFile;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WashroomPhotoStoreTest {
    private final GridFsTemplate gridFs = mock(GridFsTemplate.class);
    private final WashroomPhotoStore store = new WashroomPhotoStore(gridFs);

    @Test
    void storesJpegAndLoadsSameBytes() {
        roundTrip(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0}, "image/jpeg");
    }

    @Test
    void storesPngWithDetectedContentType() {
        roundTrip(new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47}, "image/png");
    }

    private void roundTrip(byte[] bytes, String contentType) {
        ObjectId id = new ObjectId();
        GridFSFile file = mock(GridFSFile.class);
        var uploaded = new AtomicReference<byte[]>();
        when(gridFs.store(any(InputStream.class), eq("item-1"), eq(contentType),
                eq(new Document("itemId", "item-1")))).thenAnswer(call -> {
            uploaded.set(call.<InputStream>getArgument(0).readAllBytes());
            return id;
        });
        when(gridFs.getResource(file)).thenAnswer(call -> new GridFsResource(file, new ByteArrayInputStream(uploaded.get())));
        when(file.getMetadata()).thenReturn(new Document("_contentType", contentType));
        when(gridFs.findOne(any(Query.class))).thenAnswer(call -> {
            Query query = call.getArgument(0);
            assertThat(query.getQueryObject()).isEqualTo(new Document("_id", id));
            return file;
        });

        assertThat(store.store(bytes, "item-1")).isEqualTo(id.toHexString());
        var loaded = store.load(id.toHexString()).orElseThrow();
        assertThat(loaded.bytes()).containsExactly(bytes);
        assertThat(loaded.contentType()).isEqualTo(contentType);
    }

    @Test
    void rejectsTextFileLabelledJpeg() {
        assertThatIllegalArgumentException().isThrownBy(() -> store.store(new byte[]{'t', 'e', 'x', 't'}, "file.jpg"));
        assertThatIllegalArgumentException().isThrownBy(() -> store.store(new byte[0], "item-1"));
        assertThatIllegalArgumentException().isThrownBy(() -> store.store(null, "item-1"));
        verifyNoInteractions(gridFs);
    }

    @Test
    void rejectsOverOneMegabyte() {
        byte[] bytes = new byte[1_048_577];
        bytes[0] = (byte) 0xff;
        bytes[1] = (byte) 0xd8;
        bytes[2] = (byte) 0xff;
        assertThatIllegalArgumentException().isThrownBy(() -> store.store(bytes, "item-1"));
        verifyNoInteractions(gridFs);
    }

    @Test
    void loadMissingReturnsEmpty() {
        assertThat(store.load(new ObjectId().toHexString())).isEmpty();
        assertThat(store.load("not-a-photo-id")).isEmpty();
    }
}
