package com.hostel.ordering.dto;

public record InventoryRow(
        String itemId,
        String itemName,
        boolean tracked,
        String status,
        Integer lastCount,
        Long lastCountAt,
        String lastCountBy,
        int deliveredSince,
        int takenOutSince,
        int correctedSince,
        int soldSince,
        Integer expectedNow,
        Integer lastMissing) {
}
