package com.hostel.ordering.dto;

public record CountReconciliation(
        String countEntryId,
        long periodStart,
        long periodEnd,
        String countedBy,
        int counted,
        Integer expected,
        Integer missing,
        boolean baseline) {
}
