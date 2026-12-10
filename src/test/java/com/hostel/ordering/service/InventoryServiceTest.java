package com.hostel.ordering.service;

import com.hostel.ordering.dto.CountReconciliation;
import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.repository.InventoryEntryRepository;
import com.hostel.ordering.repository.OrderRepository;
import com.hostel.ordering.repository.OtherEssentialRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {
    @Mock
    InventoryEntryRepository inventoryEntryRepository;

    @Mock
    OtherEssentialRepository otherEssentialRepository;

    @Mock
    OrderRepository orderRepository;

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
    void sync_writesSalePerItem() {
        OtherEssential coke = item("coke", "Coke", "beverages");
        coke.setAvailable(false);
        when(otherEssentialRepository.findById("coke")).thenReturn(Optional.of(coke));
        when(otherEssentialRepository.findById("chips"))
                .thenReturn(Optional.of(item("chips", "Chips", "Snacks")));
        Order order = order(line("coke", "ESSENTIAL", 2), line("coke", "ESSENTIAL", 1),
                line("coke", "MENU", 3), line("chips", "ESSENTIAL", 4));
        firstCount("coke");
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("chips")).thenReturn(List.of());
        List<InventoryEntry> entries = captureOrderEntries(order);
        long before = System.currentTimeMillis();

        inventoryService.syncSales(order.getId());

        assertEquals(1, entries.size());
        InventoryEntry sale = entries.get(0);
        assertEquals("SALE", sale.getKind());
        assertEquals(3, sale.getQuantity());
        assertEquals("coke", sale.getItemId());
        assertEquals("Coke", sale.getItemName());
        assertEquals("system", sale.getCreatedBy());
        assertEquals("order1", sale.getOrderId());
        assertTrue(sale.getCreatedAt() >= before && sale.getCreatedAt() <= System.currentTimeMillis());
        verify(inventoryEntryRepository).findByOrderId("order1");
        verify(inventoryEntryRepository).save(sale);
    }

    @Test
    void sync_isIdempotent() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("water", "ESSENTIAL", 1));
        firstCount("water");
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());
        inventoryService.syncSales(order.getId());

        assertEquals(List.of("SALE"), entries.stream().map(InventoryEntry::getKind).toList());
        assertEquals(1, entries.get(0).getQuantity());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORDERED", "DELIVERED", "CANCELLED", "CUSTOM"})
    void sync_salesFollowCheckedStatusWithoutDoubleCounting(String otherStatus) {
        when(otherEssentialRepository.findById("coke"))
                .thenReturn(Optional.of(item("coke", "Coke", "Beverages")));
        Order order = order(line("coke", "ESSENTIAL", 3));
        order.setStatus(otherStatus);
        firstCount("coke");
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());
        assertTrue(entries.isEmpty());
        order.setStatus("cHeCkEd");
        inventoryService.syncSales(order.getId());
        inventoryService.syncSales(order.getId());
        assertEquals(1, entries.size());
        order.setStatus(otherStatus);
        inventoryService.syncSales(order.getId());
        inventoryService.syncSales(order.getId());
        assertEquals(2, entries.size());
        assertNull(entries.get(1).getNote());
        order.setStatus("CHECKED");
        inventoryService.syncSales(order.getId());
        inventoryService.syncSales(order.getId());

        assertEquals(List.of("SALE", "SALE_REVERSED", "SALE"),
                entries.stream().map(InventoryEntry::getKind).toList());
        assertEquals(List.of(3, 3, 3), entries.stream().map(InventoryEntry::getQuantity).toList());
        assertEquals(3, entries.stream()
                .mapToInt(entry -> "SALE".equals(entry.getKind()) ? entry.getQuantity() : -entry.getQuantity())
                .sum());
    }

    @Test
    void sync_reversalNotesTheFirstCountStrictlyAfterTheLatestSale() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("water", "ESSENTIAL", 2));
        order.setStatus("DELIVERED");
        List<InventoryEntry> entries = captureOrderEntries(order);
        long saleAt = Instant.parse("2026-12-04T08:00:00Z").toEpochMilli();
        long countAt = Instant.parse("2026-12-04T08:35:00Z").toEpochMilli();
        InventoryEntry latestSale = entry(saleAt, "SALE", 2);
        latestSale.setOrderId(order.getId());
        InventoryEntry earlierSale = entry(saleAt - 3000, "SALE", 2);
        earlierSale.setOrderId(order.getId());
        InventoryEntry earlierReversal = entry(saleAt - 2000, "SALE_REVERSED", 2);
        earlierReversal.setOrderId(order.getId());
        entries.addAll(List.of(latestSale, earlierSale, earlierReversal));
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(entry(saleAt - 1000, "COUNT", 10), entry(saleAt, "COUNT", 10),
                        entry(countAt, "COUNT", 8), entry(countAt + 3600000, "COUNT", 8)));

        inventoryService.syncSales(order.getId());

        InventoryEntry reversal = entries.get(3);
        assertEquals("SALE_REVERSED", reversal.getKind());
        assertEquals(2, reversal.getQuantity());
        assertEquals("Order order1 left Checked after the count on 4 Dec 2026, 14:05", reversal.getNote());
    }

    @Test
    void sync_repairsPartialWrite() {
        when(otherEssentialRepository.findById("coke"))
                .thenReturn(Optional.of(item("coke", "Coke", "Beverages")));
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("coke", "ESSENTIAL", 3), line("water", "ESSENTIAL", 1));
        firstCount("water");
        List<InventoryEntry> entries = captureOrderEntries(order);
        InventoryEntry existing = entry(1, "coke", "SALE", 3);
        existing.setOrderId(order.getId());
        entries.add(existing);

        inventoryService.syncSales(order.getId());

        assertEquals(2, entries.size());
        InventoryEntry written = entries.get(1);
        assertEquals("SALE", written.getKind());
        assertEquals("water", written.getItemId());
        assertEquals(1, written.getQuantity());
        verify(inventoryEntryRepository).save(written);
    }

    @Test
    void sync_skipsOrderPlacedBeforeFirstCount() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(entry(25, "DELIVERY", 10), entry(100, "COUNT", 10)));
        Order order = order(line("water", "ESSENTIAL", 2));
        order.setCreatedAt(50L);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        inventoryService.syncSales(order.getId());

        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void sync_skipsWhenItemNeverCounted() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(entry(100, "DELIVERY", 10)));
        Order order = order(line("water", "ESSENTIAL", 2));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        inventoryService.syncSales(order.getId());

        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void sync_skipsOrderWithoutCreatedAt() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        firstCount("water");
        Order order = order(line("water", "ESSENTIAL", 2));
        order.setCreatedAt(null);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        inventoryService.syncSales(order.getId());

        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void sync_recordsOrderPlacedAfterFirstCount() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(entry(100, "COUNT", 10), entry(200, "COUNT", 8)));
        Order order = order(line("water", "ESSENTIAL", 2));
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());

        assertEquals(List.of("SALE"), entries.stream().map(InventoryEntry::getKind).toList());
        assertEquals(2, entries.get(0).getQuantity());
    }

    @Test
    void sync_existingEntriesStillReverse() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("water", "ESSENTIAL", 2));
        order.setCreatedAt(50L);
        order.setStatus("CANCELLED");
        List<InventoryEntry> entries = captureOrderEntries(order);
        InventoryEntry sale = entry(120, "SALE", 2);
        sale.setOrderId(order.getId());
        entries.add(sale);

        inventoryService.syncSales(order.getId());

        assertEquals(List.of("SALE", "SALE_REVERSED"),
                entries.stream().map(InventoryEntry::getKind).toList());
        assertEquals(2, entries.get(1).getQuantity());
    }

    @Test
    void sync_untrackedMarkerOnce() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Spring Water", "Drinks")));
        InventoryEntry priorSale = entry(1, "SALE", 2);
        priorSale.setOrderId("older-order");
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc("water"))
                .thenReturn(List.of(), List.of(priorSale));
        Order order = order(line("water", "ESSENTIAL", 2), line("water", "ESSENTIAL", 1));
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());
        assertTrue(entries.isEmpty());

        inventoryService.syncSales(order.getId());
        assertEquals(1, entries.size());
        inventoryService.syncSales(order.getId());
        assertEquals(1, entries.size());

        InventoryEntry marker = entries.get(0);
        assertEquals("UNTRACKED_SALE", marker.getKind());
        assertEquals("water", marker.getItemId());
        assertEquals("Spring Water", marker.getItemName());
        assertEquals(3, marker.getQuantity());
        assertEquals("system", marker.getCreatedBy());
        assertEquals("order1", marker.getOrderId());
    }

    @Test
    void sync_noMarkerWhenSaleAlreadyLogged() {
        when(otherEssentialRepository.findById("coke"))
                .thenReturn(Optional.of(item("coke", "Coke", "Drinks")));
        Order order = order(line("coke", "ESSENTIAL", 2));
        InventoryEntry sale = entry(160, "coke", "SALE", 2);
        sale.setOrderId(order.getId());
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(inventoryEntryRepository.findByOrderId(order.getId())).thenReturn(List.of(sale));

        inventoryService.syncSales(order.getId());

        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void sync_markerQuantityIsRemainingNetDifference() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Drinks")));
        Order order = order(line("water", "ESSENTIAL", 2));
        List<InventoryEntry> entries = captureOrderEntries(order);
        InventoryEntry sale = entry(160, "SALE", 3);
        sale.setOrderId(order.getId());
        InventoryEntry reversal = entry(170, "SALE_REVERSED", 2);
        reversal.setOrderId(order.getId());
        entries.addAll(List.of(sale, reversal));

        inventoryService.syncSales(order.getId());

        assertEquals(3, entries.size());
        assertEquals("UNTRACKED_SALE", entries.get(2).getKind());
        assertEquals(1, entries.get(2).getQuantity());
    }

    @Test
    void sync_staleStatusUsesLatestSave() {
        when(otherEssentialRepository.findById("coke"))
                .thenReturn(Optional.of(item("coke", "Coke", "Beverages")));
        Order stale = order(line("coke", "ESSENTIAL", 3));
        Order latest = order(line("coke", "ESSENTIAL", 3));
        latest.setStatus("cancelled");
        List<InventoryEntry> entries = captureOrderEntries(latest);
        InventoryEntry existing = entry(1, "coke", "SALE", 3);
        existing.setOrderId(stale.getId());
        entries.add(existing);

        inventoryService.syncSales(stale.getId());

        assertEquals(2, entries.size());
        assertEquals("SALE_REVERSED", entries.get(1).getKind());
        assertEquals(3, entries.get(1).getQuantity());
    }

    @Test
    void sync_reversesTrackedItemMissingFromOrderLines() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order();
        List<InventoryEntry> entries = captureOrderEntries(order);
        InventoryEntry existing = entry(1, "SALE", 2);
        existing.setOrderId(order.getId());
        entries.add(existing);

        inventoryService.syncSales(order.getId());

        assertEquals(2, entries.size());
        assertEquals("SALE_REVERSED", entries.get(1).getKind());
        assertEquals("water", entries.get(1).getItemId());
        assertEquals(2, entries.get(1).getQuantity());
    }

    @Test
    void sync_doesNotReverseUntrackedItems() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Drinks")));
        Order order = order(line("water", "ESSENTIAL", 2));
        order.setStatus("CANCELLED");
        InventoryEntry existing = entry(1, "SALE", 2);
        existing.setOrderId(order.getId());
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(inventoryEntryRepository.findByOrderId(order.getId())).thenReturn(List.of(existing));

        inventoryService.syncSales(order.getId());

        verify(inventoryEntryRepository, never()).save(any());
    }

    @Test
    void sync_ignoresInvalidQuantities() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("water", "ESSENTIAL", null), line("water", "ESSENTIAL", 0),
                line("water", "ESSENTIAL", -1), line("water", "ESSENTIAL", 2));
        firstCount("water");
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());

        assertEquals(List.of(2), entries.stream().map(InventoryEntry::getQuantity).toList());
    }

    @Test
    void sync_absentOrderDoesNotTouchInventory() {
        inventoryService.syncSales("missing-order");

        verifyNoInteractions(otherEssentialRepository, inventoryEntryRepository);
    }

    @Test
    void sync_acceptsQuantitiesAboveAdminLimit() {
        when(otherEssentialRepository.findById("water"))
                .thenReturn(Optional.of(item("water", "Water", "Beverages")));
        Order order = order(line("water", "ESSENTIAL", 10001));
        firstCount("water");
        List<InventoryEntry> entries = captureOrderEntries(order);

        inventoryService.syncSales(order.getId());
        order.setStatus("CANCELLED");
        inventoryService.syncSales(order.getId());

        assertEquals(List.of("SALE", "SALE_REVERSED"), entries.stream().map(InventoryEntry::getKind).toList());
        assertEquals(List.of(10001, 10001), entries.stream().map(InventoryEntry::getQuantity).toList());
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

    private void firstCount(String itemId) {
        when(inventoryEntryRepository.findByItemIdOrderByCreatedAtAscIdAsc(itemId))
                .thenReturn(List.of(entry(100, itemId, "COUNT", 10)));
    }

    private List<InventoryEntry> captureOrderEntries(Order order) {
        List<InventoryEntry> entries = new ArrayList<>();
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(inventoryEntryRepository.findByOrderId(order.getId())).thenAnswer(invocation -> List.copyOf(entries));
        doAnswer(invocation -> {
            InventoryEntry entry = invocation.getArgument(0);
            entries.add(entry);
            return entry;
        }).when(inventoryEntryRepository).save(any());
        return entries;
    }

    private static Order order(OrderItem... lines) {
        Order order = new Order();
        order.setId("order1");
        order.setCreatedAt(150L);
        order.setStatus("CHECKED");
        order.setItems(List.of(lines));
        return order;
    }

    private static OrderItem line(String itemId, String type, Integer quantity) {
        OrderItem line = new OrderItem();
        line.setMenuItemId(itemId);
        line.setMenuItemName(itemId);
        line.setType(type);
        line.setQuantity(quantity);
        return line;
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
