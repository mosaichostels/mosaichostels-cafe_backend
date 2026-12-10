package com.hostel.ordering.service;

import com.hostel.ordering.dto.CountReconciliation;
import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.repository.InventoryEntryRepository;
import com.hostel.ordering.repository.OtherEssentialRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {
    @Mock
    InventoryEntryRepository inventoryEntryRepository;

    @Mock
    OtherEssentialRepository otherEssentialRepository;

    @InjectMocks
    InventoryService inventoryService;

    @Test
    void reconcile_firstCountIsBaseline() {
        assertEquals(List.of(new CountReconciliation("1", 0, 1, "ravi", 10, null, null, true)),
                InventoryService.reconcile(List.of(entry(1, "COUNT", 10))));
    }

    @Test
    void reconcile_flagsMissing() {
        List<CountReconciliation> result = InventoryService.reconcile(List.of(
                entry(1, "COUNT", 10), entry(2, "DELIVERY", 24), entry(3, "TAKEOUT", 2),
                entry(4, "SALE", 5), entry(5, "SALE_REVERSED", 1), entry(6, "CORRECTION", -6),
                entry(7, "COUNT", 19)));

        assertEquals(2, result.size());
        assertEquals(new CountReconciliation("7", 1, 7, "ravi", 19, 22, 3, false), result.get(1));
    }

    @Test
    void reconcile_surplusIsNegativeMissing() {
        List<CountReconciliation> result = InventoryService.reconcile(List.of(
                entry(1, "COUNT", 5), entry(2, "COUNT", 7)));

        assertEquals(-2, result.get(1).missing());
    }

    @Test
    void reconcile_largeSumsDoNotOverflow() {
        List<InventoryEntry> entries = List.of(
                entry(1, "COUNT", 0), entry(2, "DELIVERY", 1_000_000_000),
                entry(3, "DELIVERY", 1_000_000_000), entry(4, "DELIVERY", 1_000_000_000),
                entry(5, "COUNT", 0));

        assertThrows(ArithmeticException.class, () -> InventoryService.reconcile(entries));
    }

    @Test
    void reconcile_movementsBeforeFirstCountIgnored() {
        List<CountReconciliation> result = InventoryService.reconcile(List.of(
                entry(1, "DELIVERY", 10), entry(2, "COUNT", 4), entry(3, "COUNT", 4)));

        assertEquals(0, result.get(1).missing());
    }

    @Test
    void reconcile_untrackedSaleForcesRebaseline() {
        List<CountReconciliation> result = InventoryService.reconcile(List.of(
                entry(1, "COUNT", 10), entry(2, "UNTRACKED_SALE", 3), entry(3, "COUNT", 6),
                entry(4, "COUNT", 5)));

        assertEquals(new CountReconciliation("3", 1, 3, "ravi", 6, null, null, true), result.get(1));
        assertEquals(new CountReconciliation("4", 3, 4, "ravi", 5, 6, 1, false), result.get(2));
    }

    @Test
    void reconcile_sameTimestampOrderedById() {
        InventoryEntry first = entry(1, "COUNT", 10);
        InventoryEntry second = entry(2, "COUNT", 6);
        second.setCreatedAt(first.getCreatedAt());
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(second, first));

        InventoryHistory history = inventoryService.history("water");

        assertEquals(List.of(second, first), history.entries());
        assertEquals(List.of(
                new CountReconciliation("2", 1, 1, "ravi", 6, 10, 4, false),
                new CountReconciliation("1", 0, 1, "ravi", 10, null, null, true)), history.counts());
        assertFalse(history.tracked());
        assertEquals("Water", history.itemName());
    }

    @ParameterizedTest
    @MethodSource("rejectedEntries")
    void record_rejects(String kind, int quantity, String note, String category, boolean deleted) {
        OtherEssential item = item("water", "Water", category);
        item.setDeleted(deleted);
        when(otherEssentialRepository.findById("water")).thenReturn(Optional.of(item));

        assertThrows(IllegalArgumentException.class,
                () -> inventoryService.record(new InventoryEntryRequest("water", kind, quantity, note), "ravi"));
        verify(inventoryEntryRepository, never()).save(any());
    }

    private static Stream<Arguments> rejectedEntries() {
        return Stream.of(
                Arguments.of("SALE", 1, null, "Beverages", false),
                Arguments.of("FOO", 1, null, "Beverages", false),
                Arguments.of("DELIVERY", 0, null, "Beverages", false),
                Arguments.of("COUNT", -1, null, "Beverages", false),
                Arguments.of("CORRECTION", 0, "Correction", "Beverages", false),
                Arguments.of("CORRECTION", -1, "  ", "Beverages", false),
                Arguments.of("COUNT", 0, null, "Beverages", true),
                Arguments.of("COUNT", 0, null, "Snacks", false),
                Arguments.of("COUNT", 0, "a".repeat(201), "Beverages", false));
    }

    @Test
    void record_rejectsMissingItem() {
        assertThrows(IllegalArgumentException.class,
                () -> inventoryService.record(new InventoryEntryRequest("unknown", "COUNT", 0, null), "ravi"));
        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void record_rejectsQuantityAbove10000() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));

        assertEquals("Quantity must be at most 10000", assertThrows(IllegalArgumentException.class,
                () -> inventoryService.record(new InventoryEntryRequest("water", "DELIVERY", 10001, null), "ravi"))
                .getMessage());
        assertEquals("Quantity must be at most 10000", assertThrows(IllegalArgumentException.class,
                () -> inventoryService.record(new InventoryEntryRequest("water", "CORRECTION", -10001, "Correction"),
                        "ravi")).getMessage());
        verify(inventoryEntryRepository, never()).save(any());

        when(inventoryEntryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        InventoryEntry entry = inventoryService.record(new InventoryEntryRequest("water", "DELIVERY", 10000, null),
                "ravi");
        assertEquals(10000, entry.getQuantity());
        verify(inventoryEntryRepository).save(entry);
    }

    @Test
    void record_setsServerFields() {
        OtherEssential item = item("water", "Water", "beverages");
        item.setAvailable(false);
        when(otherEssentialRepository.findById("water")).thenReturn(Optional.of(item));
        when(inventoryEntryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        long before = System.currentTimeMillis();

        InventoryEntry entry = inventoryService.record(new InventoryEntryRequest("water", "COUNT", 0, null), "ravi");

        assertTrue(entry.getCreatedAt() >= before && entry.getCreatedAt() <= System.currentTimeMillis());
        assertEquals("ravi", entry.getCreatedBy());
        assertEquals("water", entry.getItemId());
        assertEquals("Water", entry.getItemName());
        assertEquals("COUNT", entry.getKind());
        assertEquals(0, entry.getQuantity());
        assertNull(entry.getOrderId());
        verify(inventoryEntryRepository).save(entry);
    }

    @Test
    void summary_statuses() {
        OtherEssential water = item("water", "Water", "Beverages");
        OtherEssential cola = item("cola", "Cola", "beverages");
        OtherEssential tonic = item("tonic", "Tonic", "Beverages");
        OtherEssential juice = item("juice", "Apple Juice", "Drinks");
        OtherEssential crisps = item("crisps", "Crisps", "Snacks");
        when(otherEssentialRepository.findAll()).thenReturn(List.of(water, cola, tonic, juice, crisps));
        when(inventoryEntryRepository.findAllByOrderByCreatedAtAscIdAsc()).thenReturn(List.of(
                entry(1, "water", "COUNT", 10), entry(2, "cola", "DELIVERY", 7),
                entry(3, "tonic", "COUNT", 5), entry(4, "juice", "COUNT", 4),
                entry(5, "water", "COUNT", 9), entry(6, "tonic", "UNTRACKED_SALE", 1),
                entry(7, "water", "DELIVERY", 12), entry(8, "water", "TAKEOUT", 2),
                entry(9, "water", "CORRECTION", -3), entry(10, "water", "SALE", 5),
                entry(11, "water", "SALE_REVERSED", 1)));

        assertEquals(List.of(
                new InventoryRow("cola", "Cola", true, "NOT_COUNTED", null, null, null, 0, 0, 0, 0, null, null),
                new InventoryRow("tonic", "Tonic", true, "NEEDS_RECOUNT", 5, 3L, "ravi", 0, 0, 0, 0, null, null),
                new InventoryRow("water", "Water", true, "OK", 9, 5L, "ravi", 12, 2, -3, 4, 12, 1),
                new InventoryRow("juice", "Apple Juice", false, "NEEDS_RECOUNT", 4, 4L, "ravi",
                        0, 0, 0, 0, null, null)), inventoryService.summary());
    }

    @Test
    void history_requiresTrackedItemOrEntries() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));

        assertEquals(new InventoryHistory("water", "Water", true, List.of(), List.of()),
                inventoryService.history("water"));
        assertThrows(IllegalArgumentException.class, () -> inventoryService.history("unknown"));
    }

    private static InventoryEntry entry(long time, String kind, int quantity) {
        return entry(time, "water", kind, quantity);
    }

    private static InventoryEntry entry(long time, String itemId, String kind, int quantity) {
        InventoryEntry entry = new InventoryEntry();
        entry.setId(Long.toString(time));
        entry.setItemId(itemId);
        entry.setItemName("Water");
        entry.setKind(kind);
        entry.setQuantity(quantity);
        entry.setCreatedBy("ravi");
        entry.setCreatedAt(time);
        return entry;
    }

    private static OtherEssential item(String id, String name, String category) {
        OtherEssential item = new OtherEssential();
        item.setId(id);
        item.setName(name);
        item.setCategory(category);
        return item;
    }
}
