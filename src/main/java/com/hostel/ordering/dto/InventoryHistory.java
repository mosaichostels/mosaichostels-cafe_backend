package com.hostel.ordering.dto;

import com.hostel.ordering.model.InventoryEntry;

import java.util.List;

public record InventoryHistory(
        String itemId,
        String itemName,
        boolean tracked,
        List<InventoryEntry> entries,
        List<CountReconciliation> counts) {
}
