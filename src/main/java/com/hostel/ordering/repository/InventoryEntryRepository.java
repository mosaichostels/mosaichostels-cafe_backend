package com.hostel.ordering.repository;

import com.hostel.ordering.model.InventoryEntry;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface InventoryEntryRepository extends MongoRepository<InventoryEntry, String> {
    List<InventoryEntry> findByItemIdOrderByCreatedAtAscIdAsc(String itemId);

    List<InventoryEntry> findByOrderId(String orderId);

    List<InventoryEntry> findAllByOrderByCreatedAtAscIdAsc();
}
