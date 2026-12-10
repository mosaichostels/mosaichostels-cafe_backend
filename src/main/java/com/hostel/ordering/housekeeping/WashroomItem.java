package com.hostel.ordering.housekeeping;

import java.util.ArrayList;
import java.util.List;

import lombok.Getter;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Getter
@Setter
@Document("washroom_items")
public class WashroomItem {
    @Id
    private String id;
    private String dormKey;
    private String dormName;
    private WashroomStatus status;
    private String createdBy;
    private long createdAt;
    private String doneBy;
    private Long doneAt;
    private String photoId;
    private List<String> previousPhotoIds = new ArrayList<>();
    private String rejectReason;
    private String rejectedBy;
    private Long rejectedAt;
    private String verifiedBy;
    private Long verifiedAt;

    // Both OPEN and DONE retain this key. Verification unsets it to free the dorm.
    @Indexed(unique = true, sparse = true)
    private String openKey;
}
