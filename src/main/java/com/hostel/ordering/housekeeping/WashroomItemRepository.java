package com.hostel.ordering.housekeeping;

import java.util.List;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface WashroomItemRepository extends MongoRepository<WashroomItem, String> {
    boolean existsByOpenKey(String openKey);

    List<WashroomItem> findByStatusOrderByCreatedAtAsc(WashroomStatus status);
}
