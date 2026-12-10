package com.hostel.ordering.service;

import com.hostel.ordering.dto.CountReconciliation;
import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.repository.InventoryEntryRepository;
import com.hostel.ordering.repository.OtherEssentialRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class InventoryService {
    public static final String BEVERAGES = "Beverages";

    private static final Comparator<InventoryEntry> ENTRY_ORDER = Comparator
            .comparing(InventoryEntry::getCreatedAt)
            .thenComparing(InventoryEntry::getId);

    private final InventoryEntryRepository inventoryEntryRepository;
    private final OtherEssentialRepository otherEssentialRepository;

    public InventoryService(InventoryEntryRepository inventoryEntryRepository,
                            OtherEssentialRepository otherEssentialRepository) {
        this.inventoryEntryRepository = inventoryEntryRepository;
        this.otherEssentialRepository = otherEssentialRepository;
    }

    public static boolean isTracked(OtherEssential item) {
        return item != null && !item.isDeleted() && BEVERAGES.equalsIgnoreCase(item.getCategory());
    }

    public InventoryEntry record(InventoryEntryRequest req, String username) {
        if (req.itemId() == null || req.itemId().isBlank()) {
            throw new IllegalArgumentException("Item ID is required");
        }
        OtherEssential item = otherEssentialRepository.findById(req.itemId())
                .filter(InventoryService::isTracked)
                .orElseThrow(() -> new IllegalArgumentException("Inventory is only tracked for Beverages"));

        if (req.kind() == null || req.kind().isBlank()) {
            throw new IllegalArgumentException("Inventory entry kind is required");
        }
        Integer quantity = req.quantity();
        if (quantity == null) {
            throw new IllegalArgumentException("Inventory entry quantity is required");
        }
        if (Math.abs((long) quantity) > 10000) {
            throw new IllegalArgumentException("Quantity must be at most 10000");
        }
        boolean validQuantity = switch (req.kind()) {
            case "DELIVERY", "TAKEOUT" -> quantity > 0;
            case "COUNT" -> quantity >= 0;
            case "CORRECTION" -> quantity != 0;
            default -> throw new IllegalArgumentException("Invalid inventory entry kind");
        };
        if (!validQuantity) {
            throw new IllegalArgumentException("Invalid quantity for " + req.kind());
        }
        String note = req.note();
        if (note != null && note.length() > 200) {
            throw new IllegalArgumentException("Note must be at most 200 characters");
        }
        if ("CORRECTION".equals(req.kind()) && (note == null || note.isBlank())) {
            throw new IllegalArgumentException("A correction requires a note");
        }

        InventoryEntry entry = new InventoryEntry();
        entry.setItemId(item.getId());
        entry.setItemName(item.getName());
        entry.setKind(req.kind());
        entry.setQuantity(quantity);
        entry.setNote(note);
        entry.setCreatedBy(username);
        entry.setCreatedAt(System.currentTimeMillis());
        return inventoryEntryRepository.save(entry);
    }

    public List<InventoryRow> summary() {
        Map<String, List<InventoryEntry>> entriesByItem = new HashMap<>();
        for (InventoryEntry entry : inventoryEntryRepository.findAllByOrderByCreatedAtAscIdAsc()) {
            entriesByItem.computeIfAbsent(entry.getItemId(), id -> new ArrayList<>()).add(entry);
        }

        List<InventoryRow> rows = new ArrayList<>();
        for (OtherEssential item : otherEssentialRepository.findAll()) {
            List<InventoryEntry> entries = entriesByItem.remove(item.getId());
            if (isTracked(item) || entries != null) {
                rows.add(summarize(item.getId(), item, entries == null ? List.of() : entries));
            }
        }
        entriesByItem.forEach((id, entries) -> rows.add(summarize(id, null, entries)));
        rows.sort(Comparator.comparing(InventoryRow::tracked).reversed()
                .thenComparing(InventoryRow::itemName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(InventoryRow::itemId));
        return rows;
    }

    public InventoryHistory history(String itemId) {
        OtherEssential item = otherEssentialRepository.findById(itemId).orElse(null);
        boolean tracked = isTracked(item);
        List<InventoryEntry> entries = new ArrayList<>(
                inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc(itemId));
        if (!tracked && entries.isEmpty()) {
            throw new IllegalArgumentException("No inventory history for this item");
        }
        entries.sort(ENTRY_ORDER);
        String name = itemName(item, entries);
        List<CountReconciliation> counts = reconcile(entries);
        Collections.reverse(entries);
        Collections.reverse(counts);
        return new InventoryHistory(itemId, name, tracked, entries, counts);
    }

    public static List<CountReconciliation> reconcile(List<InventoryEntry> ascending) {
        StockPeriod period = new StockPeriod();
        List<CountReconciliation> counts = new ArrayList<>();
        for (InventoryEntry entry : ascending) {
            CountReconciliation count = period.apply(entry);
            if (count != null) {
                counts.add(count);
            }
        }
        return counts;
    }

    private static InventoryRow summarize(String itemId, OtherEssential item, List<InventoryEntry> entries) {
        StockPeriod period = new StockPeriod();
        for (InventoryEntry entry : entries) {
            period.apply(entry);
        }
        boolean tracked = isTracked(item);
        String name = itemName(item, entries);
        InventoryEntry lastCount = period.lastCount;
        if (lastCount == null) {
            return new InventoryRow(itemId, name, tracked, "NOT_COUNTED", null, null, null,
                    0, 0, 0, 0, null, null);
        }
        boolean needsRecount = !tracked || period.gap;
        return new InventoryRow(itemId, name, tracked, needsRecount ? "NEEDS_RECOUNT" : "OK",
                lastCount.getQuantity(), lastCount.getCreatedAt(), lastCount.getCreatedBy(),
                Math.toIntExact(period.delivered), Math.toIntExact(period.takenOut),
                Math.toIntExact(period.corrected), Math.toIntExact(period.sold),
                needsRecount ? null : Math.toIntExact(period.expected()), period.lastMissing);
    }

    private static String itemName(OtherEssential item, List<InventoryEntry> ascending) {
        if (item != null && !item.isDeleted()) {
            return item.getName();
        }
        return ascending.get(ascending.size() - 1).getItemName();
    }

    private static class StockPeriod {
        private InventoryEntry lastCount;
        private Integer lastMissing;
        private boolean gap;
        private long delivered;
        private long takenOut;
        private long corrected;
        private long sold;

        private long expected() {
            return lastCount.getQuantity() + delivered - takenOut + corrected - sold;
        }

        private CountReconciliation apply(InventoryEntry entry) {
            int quantity = entry.getQuantity();
            if ("COUNT".equals(entry.getKind())) {
                long start = lastCount == null ? 0 : lastCount.getCreatedAt();
                boolean baseline = lastCount == null || gap;
                long expected = baseline ? 0 : expected();
                lastMissing = baseline ? null : Math.toIntExact(expected - quantity);
                lastCount = entry;
                gap = false;
                delivered = takenOut = corrected = sold = 0;
                return new CountReconciliation(entry.getId(), start, entry.getCreatedAt(),
                        entry.getCreatedBy(), quantity, baseline ? null : Math.toIntExact(expected), lastMissing, baseline);
            }
            if (lastCount == null) {
                return null;
            }
            switch (entry.getKind()) {
                case "DELIVERY" -> delivered += quantity;
                case "TAKEOUT" -> takenOut += quantity;
                case "CORRECTION" -> corrected += quantity;
                case "SALE" -> sold += quantity;
                case "SALE_REVERSED" -> sold -= quantity;
                case "UNTRACKED_SALE" -> gap = true;
            }
            return null;
        }
    }
}
