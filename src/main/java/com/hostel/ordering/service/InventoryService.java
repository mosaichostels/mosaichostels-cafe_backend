package com.hostel.ordering.service;

import com.hostel.ordering.dto.CountReconciliation;
import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.pms.PmsDates;
import com.hostel.ordering.repository.InventoryEntryRepository;
import com.hostel.ordering.repository.OrderRepository;
import com.hostel.ordering.repository.OtherEssentialRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class InventoryService {
    public static final String BEVERAGES = "Beverages";

    private static final Comparator<InventoryEntry> ENTRY_ORDER = Comparator
            .comparing(InventoryEntry::getCreatedAt)
            .thenComparing(InventoryEntry::getId);
    private static final DateTimeFormatter COUNT_NOTE_DATE =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH).withZone(PmsDates.IST);

    private final InventoryEntryRepository inventoryEntryRepository;
    private final OtherEssentialRepository otherEssentialRepository;
    private final OrderRepository orderRepository;

    public InventoryService(InventoryEntryRepository inventoryEntryRepository,
                            OtherEssentialRepository otherEssentialRepository,
                            OrderRepository orderRepository) {
        this.inventoryEntryRepository = inventoryEntryRepository;
        this.otherEssentialRepository = otherEssentialRepository;
        this.orderRepository = orderRepository;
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

    // shortcut: serialises syncs in one JVM; needs a DB-level guard if the backend ever runs more than one instance.
    public synchronized void syncSales(String orderId) {
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            return;
        }

        Map<String, Long> desiredByItem = new LinkedHashMap<>();
        Map<String, String> orderItemNames = new HashMap<>();
        boolean checked = "CHECKED".equalsIgnoreCase(order.getStatus());
        if (order.getItems() != null) {
            for (OrderItem line : order.getItems()) {
                String itemId = line.getMenuItemId();
                desiredByItem.putIfAbsent(itemId, 0L);
                Integer quantity = line.getQuantity();
                if (checked && "ESSENTIAL".equals(line.getType()) && quantity != null && quantity > 0) {
                    desiredByItem.merge(itemId, quantity.longValue(), Long::sum);
                    orderItemNames.putIfAbsent(itemId, line.getMenuItemName());
                }
            }
        }

        Map<String, List<InventoryEntry>> entriesByItem = new HashMap<>();
        for (InventoryEntry entry : inventoryEntryRepository.findByOrderId(orderId)) {
            String itemId = entry.getItemId();
            desiredByItem.putIfAbsent(itemId, 0L);
            entriesByItem.computeIfAbsent(itemId, id -> new ArrayList<>()).add(entry);
        }

        for (Map.Entry<String, Long> desiredItem : desiredByItem.entrySet()) {
            String itemId = desiredItem.getKey();
            long desired = desiredItem.getValue();
            List<InventoryEntry> entries = entriesByItem.getOrDefault(itemId, List.of());
            if (desired == 0 && entries.isEmpty()) {
                continue;
            }
            long currentNet = 0;
            for (InventoryEntry entry : entries) {
                switch (entry.getKind()) {
                    case "SALE" -> currentNet += entry.getQuantity();
                    case "SALE_REVERSED" -> currentNet -= entry.getQuantity();
                }
            }
            long diff = desired - currentNet;
            OtherEssential item = otherEssentialRepository.findById(itemId).orElse(null);
            if (isTracked(item)) {
                if (entries.isEmpty()) {
                    Long firstCountAt = inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc(itemId)
                            .stream()
                            .filter(entry -> "COUNT".equals(entry.getKind()))
                            .findFirst()
                            .map(InventoryEntry::getCreatedAt)
                            .orElse(null);
                    Long orderCreatedAt = order.getCreatedAt();
                    if (firstCountAt == null || orderCreatedAt == null || orderCreatedAt < firstCountAt) {
                        continue;
                    }
                }
                if (diff != 0) {
                    String kind = diff > 0 ? "SALE" : "SALE_REVERSED";
                    String note = diff < 0 ? reversalNote(orderId, itemId, entries) : null;
                    InventoryEntry entry = systemEntry(orderId, itemId, item.getName(), kind,
                            Math.toIntExact(Math.abs(diff)));
                    entry.setNote(note);
                    inventoryEntryRepository.save(entry);
                }
            } else if (diff > 0 && entries.stream().noneMatch(entry -> "UNTRACKED_SALE".equals(entry.getKind()))
                    && (!entries.isEmpty()
                        || !inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc(itemId).isEmpty())) {
                String name = item == null ? orderItemNames.get(itemId) : item.getName();
                inventoryEntryRepository.save(systemEntry(orderId, itemId, name, "UNTRACKED_SALE",
                        Math.toIntExact(diff)));
            }
        }
    }

    private String reversalNote(String orderId, String itemId, List<InventoryEntry> entries) {
        return entries.stream()
                .filter(entry -> "SALE".equals(entry.getKind()))
                .map(InventoryEntry::getCreatedAt)
                .max(Long::compareTo)
                .flatMap(saleAt -> inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc(itemId)
                        .stream()
                        .filter(entry -> "COUNT".equals(entry.getKind()) && entry.getCreatedAt() > saleAt)
                        .findFirst())
                .map(count -> "Order " + orderId + " left Checked after the count on "
                        + COUNT_NOTE_DATE.format(Instant.ofEpochMilli(count.getCreatedAt())))
                .orElse(null);
    }

    private static InventoryEntry systemEntry(String orderId, String itemId, String itemName, String kind,
                                              int quantity) {
        InventoryEntry entry = new InventoryEntry();
        entry.setItemId(itemId);
        entry.setItemName(itemName);
        entry.setKind(kind);
        entry.setQuantity(quantity);
        entry.setOrderId(orderId);
        entry.setCreatedBy("system");
        entry.setCreatedAt(System.currentTimeMillis());
        return entry;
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
