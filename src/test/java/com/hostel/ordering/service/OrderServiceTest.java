package com.hostel.ordering.service;

import com.hostel.ordering.controller.OrderController;
import com.hostel.ordering.dto.CreateOrderRequest;
import com.hostel.ordering.ezee.EzeeChargePostService;
import com.hostel.ordering.ezee.RoomQueryResult;
import com.hostel.ordering.model.Dormitory;
import com.hostel.ordering.model.KitchenHours;
import com.hostel.ordering.model.MenuItem;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.OrderStatusConfig;
import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.repository.KitchenHoursRepository;
import com.hostel.ordering.repository.MenuItemRepository;
import com.hostel.ordering.repository.OrderRepository;
import com.hostel.ordering.repository.OtherEssentialRepository;
import com.hostel.ordering.ezee.EzeeClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    MenuItemRepository menuItemRepository;

    @Mock
    OtherEssentialRepository otherEssentialRepository;

    @Mock
    EzeeClient ezeeClient;

    @Mock
    OrderRepository orderRepository;

    @Mock
    FCMNotificationService fcmNotificationService;

    @Mock
    AuditService auditService;

    @Mock
    OrderStatusService orderStatusService;

    @Mock
    com.hostel.ordering.ezee.EzeeChargePostService ezeeChargePostService;

    @Mock
    IdempotencyService idempotencyService;

    @Mock
    DormitoryService dormitoryService;

    @Mock
    InventoryService inventoryService;

    @InjectMocks
    OrderService orderService;

    @Mock
    KitchenHoursRepository kitchenHoursRepository;

    private KitchenHoursService kitchenHoursService;
    private Order order;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneOffset.UTC);
        kitchenHoursService = new KitchenHoursService(kitchenHoursRepository, auditService, clock);
        order = new Order();
        order.setItems(new ArrayList<>());
        orderService = new OrderService(null, null, null, null, menuItemRepository, otherEssentialRepository, null, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
    }

    @Test
    void createOrder_syncsInventoryAfterSave() {
        CreateOrderRequest request = prepareOrderCreation();

        Order result = chargeService().createOrder(request, "Guest", "key1");

        assertSame(order, result);
        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(any(Order.class));
        calls.verify(inventoryService).syncSales("order1");
    }

    @ParameterizedTest
    @CsvSource({"DELIVERED, cancelled", "cancelled, ORDERED", "cancelled, CANCELLED", "ORDERED, DELIVERED"})
    void updateStatus_syncsInventoryAfterEverySave(String oldStatus, String newStatus) {
        prepareStatusUpdate(oldStatus, newStatus);

        assertSame(order, chargeService().updateOrderStatus("order1", newStatus, "admin", null));

        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(order);
        calls.verify(inventoryService).syncSales("order1");
    }

    @Test
    void updateStatus_syncsInventoryAfterSavingTheVoidNote() {
        prepareStatusUpdate("DELIVERED", "CANCELLED");
        order.setChargePostStatus("QUEUED");
        when(ezeeChargePostService.voidPost(order)).thenReturn(order);

        assertSame(order, chargeService().updateOrderStatus("order1", "CANCELLED", "admin", null));

        InOrder calls = inOrder(orderRepository, inventoryService, ezeeChargePostService);
        calls.verify(orderRepository).save(order);
        calls.verify(inventoryService).syncSales("order1");
        calls.verify(ezeeChargePostService).voidPost(order);
        calls.verify(orderRepository).save(order);
        calls.verify(inventoryService).syncSales("order1");
    }

    @Test
    void cancellingAlreadyServedOrderStillNotifiesAdmin() {
        prepareStatusUpdate("DELIVERED", "CANCELLED");
        order.setAlreadyServed(true);

        chargeService().updateOrderStatus("order1", "CANCELLED", "admin", null);

        verify(fcmNotificationService).sendOrderCancelledNotification(order);
    }

    @Test
    void inventoryFailure_doesNotFailOrder() {
        CreateOrderRequest request = prepareOrderCreation();
        doThrow(new IllegalStateException("inventory unavailable")).when(inventoryService).syncSales("order1");

        assertSame(order, chargeService().createOrder(request, "Guest", "key1"));

        verify(auditService).logAction(eq("INVENTORY_WRITE_FAILED"), contains("order1"));
        verify(fcmNotificationService).sendNewOrderNotification(order);
    }

    @Test
    void inventoryAndItsAuditFailure_doNotFailStatusUpdate() {
        prepareStatusUpdate("DELIVERED", "CANCELLED");
        doThrow(new IllegalStateException("inventory unavailable")).when(inventoryService).syncSales("order1");
        doThrow(new IllegalStateException("audit unavailable")).when(auditService)
                .logAction(eq("INVENTORY_WRITE_FAILED"), contains("order1"));

        assertSame(order, chargeService().updateOrderStatus("order1", "CANCELLED", "admin", null));

        verify(auditService).logAction(eq("INVENTORY_WRITE_FAILED"), contains("order1"));
        verify(fcmNotificationService).sendOrderCancelledNotification(order);
    }

    @Test
    void deleteOrder_neverTouchesInventory() {
        order.setId("order1");
        order.setStatus("DELIVERED");
        when(orderRepository.findById("order1")).thenReturn(Optional.of(order));

        chargeService().deleteOrder("order1");

        verify(orderRepository).delete(order);
        verifyNoInteractions(inventoryService);
    }

    @Test
    void deleteAllOrders_neverTouchesInventory() {
        order.setStatus("DELIVERED");
        when(orderRepository.findAll()).thenReturn(List.of(order));

        assertEquals(1, chargeService().deleteAllOrders());

        verify(orderRepository).deleteAll(List.of(order));
        verifyNoInteractions(inventoryService);
    }

    private CreateOrderRequest prepareOrderCreation() {
        OtherEssential water = new OtherEssential();
        water.setId("water");
        water.setName("Water");
        water.setPrice(20.0);
        water.setCategory("Beverages");
        when(otherEssentialRepository.findById("water")).thenReturn(Optional.of(water));
        when(dormitoryService.getAllDormitories()).thenReturn(List.of(new Dormitory("Dorm")));

        CreateOrderRequest request = new CreateOrderRequest();
        request.setBookingName("Guest");
        request.setDormitory("Dorm");
        request.setItems(List.of(chargeItem("water")));
        order.setId("order1");
        when(orderRepository.save(any(Order.class))).thenReturn(order);
        return request;
    }

    private void prepareStatusUpdate(String oldStatus, String newStatus) {
        order.setId("order1");
        order.setStatus(oldStatus);
        when(orderRepository.findById("order1")).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);
        when(orderStatusService.getAllStatuses())
                .thenReturn(List.of(new OrderStatusConfig(newStatus, newStatus, "green", false)));
    }

    @Test
    void repriceOrder_withTamperedTotal_recomputesCorrectly() {
        // Client sends tampered totalAmount=999999, but actual price is 100
        OrderItem item = new OrderItem();
        item.setMenuItemId("item1");
        item.setMenuItemName("Test Item");
        item.setQuantity(2);
        item.setPrice(999999.0);
        item.setSubtotal(999999.0);
        order.setItems(List.of(item));
        order.setTotalAmount(999999.0);

        com.hostel.ordering.model.MenuItem menuItem = new com.hostel.ordering.model.MenuItem();
        menuItem.setId("item1");
        menuItem.setName("Test");
        menuItem.setPrice(100.0);
        when(menuItemRepository.findById("item1")).thenReturn(Optional.of(menuItem));

        orderService.repriceOrder(order);

        assertEquals(200.0, order.getTotalAmount(), "Server should recompute total as 100*2=200");
        assertEquals(100.0, item.getPrice(), "Server should set price to 100");
        assertEquals(200.0, item.getSubtotal(), "Server should set subtotal to 200");
    }

    @Test
    void repriceOrder_withUnknownItem_throwsException() {
        OrderItem item = new OrderItem();
        item.setMenuItemId("unknown");
        item.setMenuItemName("Unknown");
        item.setQuantity(1);
        order.setItems(List.of(item));

        when(menuItemRepository.findById("unknown")).thenReturn(Optional.empty());
        when(otherEssentialRepository.findById("unknown")).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> orderService.repriceOrder(order),
                "Should throw exception for unknown item");
    }

    @Test
    void repriceOrder_withInvalidQuantity_throwsException() {
        OrderItem item = new OrderItem();
        item.setMenuItemId("item1");
        item.setMenuItemName("Test");
        item.setQuantity(0);
        order.setItems(List.of(item));

        assertThrows(IllegalArgumentException.class, () -> orderService.repriceOrder(order),
                "Should throw exception for quantity < 1");
    }

    @Test
    void repriceOrder_withTooManyItems_throwsException() {
        List<OrderItem> items = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            OrderItem item = new OrderItem();
            item.setMenuItemId("item" + i);
            item.setMenuItemName("Item " + i);
            item.setQuantity(1);
            items.add(item);
        }
        order.setItems(items);

        assertThrows(IllegalArgumentException.class, () -> orderService.repriceOrder(order),
                "Should throw exception for >50 items");
    }

    @Test
    void searchEzeeCandidates_byName_returnsMatchingRowsCaseInsensitive() {
        OrderService svc = new OrderService(null, null, null, null, menuItemRepository, otherEssentialRepository, null, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        LinkedHashMap<String, String> row1 = new LinkedHashMap<>();
        row1.put("guestname", "Mr. Joy");
        row1.put("room", "106");
        row1.put("roomtype", "8 - Bed Mixed Dorm");

        LinkedHashMap<String, String> row2 = new LinkedHashMap<>();
        row2.put("guestname", "Mrs Sophia");
        row2.put("room", "201");
        row2.put("roomtype", "101 - Private Room");

        when(ezeeClient.postForRoomRows(org.mockito.ArgumentMatchers.argThat(
                m -> m != null && "roomlist".equals(m.get("oprn")))))
                .thenReturn(List.of(row1, row2));

        List<Map<String, String>> result = svc.searchEzeeCandidates("joy");

        assertEquals(1, result.size());
        assertEquals("Mr. Joy", result.get(0).get("guestname"));
    }

    @Test
    void searchEzeeCandidates_blankName_returnsWholeRoomlist() {
        OrderService svc = new OrderService(null, null, null, null, menuItemRepository, otherEssentialRepository, null, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        LinkedHashMap<String, String> row1 = new LinkedHashMap<>();
        row1.put("guestname", "Mr. Joy");
        row1.put("room", "106");

        when(ezeeClient.postForRoomRows(org.mockito.ArgumentMatchers.argThat(
                m -> m != null && "roomlist".equals(m.get("oprn")))))
                .thenReturn(List.of(row1));

        List<Map<String, String>> result = svc.searchEzeeCandidates(null);

        assertEquals(1, result.size());
    }

    @Test
    void searchEzeeCandidates_ezeeThrows_surfacesUnavailableInsteadOfEmptyList() {
        OrderService svc = new OrderService(null, null, null, null, menuItemRepository, otherEssentialRepository, null, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        when(ezeeClient.postForRoomRows(org.mockito.ArgumentMatchers.argThat(
                m -> m != null && "roomlist".equals(m.get("oprn")))))
                .thenThrow(new IllegalStateException("connection refused"));

        assertThrows(com.hostel.ordering.ezee.EzeeUnavailableException.class, () -> svc.searchEzeeCandidates("joy"));
    }

    @Test
    void chargepost_rejectsOmittedFolioBeforeClaimingOrder() {
        OrderController controller = new OrderController(chargeService(), auditService, null);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> controller.postCharge("order1", Map.of("room", "106"), "retry-key", null));

        assertEquals("This version of the staff app can't post charges safely. "
                + "Update the Mosaic staff app to 1.10.5 or newer, or use the web admin.", ex.getMessage());
        verifyNoInteractions(orderRepository, ezeeChargePostService, ezeeClient, idempotencyService);
    }

    @Test
    void chargepost_rejectsBlankFolioBeforeClaimingOrder() {
        OrderController controller = new OrderController(chargeService(), auditService, null);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> controller.postCharge("order1", Map.of("room", "106", "folio", " "), "retry-key", null));

        assertEquals("This guest has no folio in eZee, so the charge can't be posted. "
                + "Check the booking in eZee.", ex.getMessage());
        verifyNoInteractions(orderRepository, ezeeChargePostService, ezeeClient, idempotencyService);
    }

    @Test
    void chargepost_selectsTheRequestedOccupantInASharedRoom() {
        OrderController controller = chargeControllerWithRealPosting();
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("10", "1001", "11", "1002"));
        when(ezeeClient.postExtraCharge(eq("1002"), eq("11"), any(), any(), any(), any()))
                .thenReturn(Map.of("status", "ok"));

        Order saved = controller.postCharge("order1",
                Map.of("room", "106", "folio", "11", "reservation", "1002"), null, null).getBody();

        assertEquals("CHECKED", saved.getStatus());
        assertEquals("11", saved.getChargePostFolio());
        assertEquals("1002", saved.getChargePostReservation());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void chargepost_rejectsMissingFolioOrReservation(boolean sameFolio) {
        OrderController controller = chargeControllerWithRealPosting();
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants(sameFolio ? "11" : "10", "1001"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> controller.postCharge("order1",
                        Map.of("room", "106", "folio", "11", "reservation", "1002"), null, null));

        assertEquals("The selected guest is no longer in room 106. Search again.", ex.getMessage());
        assertEquals("FAILED", order.getChargePostStatus());
        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(order);
        calls.verify(inventoryService).syncSales("order1");
        verify(ezeeClient, never()).postExtraCharge(any(), any(), any(), any(), any(), any());
    }

    @Test
    void chargepost_folioErrorDoesNotRetryWithADifferentReservation() {
        OrderController controller = chargeControllerWithRealPosting();
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("11", "1002"), occupants("11", "2002"));
        when(ezeeClient.postExtraCharge(eq("1002"), eq("11"), any(), any(), any(), any()))
                .thenReturn(Map.of("status", "error", "msg", "folio unavailable"));

        assertThrows(IllegalArgumentException.class,
                () -> controller.postCharge("order1", Map.of("room", "106", "folio", "11"), null, null));

        verify(ezeeClient, never()).postExtraCharge(eq("2002"), any(), any(), any(), any(), any());
    }

    @Test
    void chargepost_acknowledgedRetryUsesTheRecordedReservationInASharedRoom() {
        OrderController controller = chargeControllerWithRealPosting();
        when(orderRepository.claimForChargePost("order1", "106", true)).thenReturn(order);
        order.setChargePostedItems(List.of("UNCONFIRMED:a#0"));
        order.setChargePostFolio("11");
        order.setChargePostReservation("1002");
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("10", "1001", "11", "1002"));
        when(ezeeClient.postExtraCharge(eq("1002"), eq("11"), any(), any(), any(), any()))
                .thenReturn(Map.of("status", "ok"));

        Order saved = controller.postCharge("order1",
                Map.of("room", "106", "folio", "11", "acknowledgeUnconfirmed", "true"), null, null).getBody();

        assertEquals("CHECKED", saved.getStatus());
        assertEquals(List.of("a#0"), saved.getChargePostedItems());
    }

    @Test
    void chargepost_savesEachLineBeforeSendingAndAfterConfirmation() {
        OrderController controller = chargeControllerWithRealPosting();
        order.setItems(List.of(chargeItem("a"), chargeItem("b")));
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("11", "1002"));
        List<List<String>> persisted = new ArrayList<>();
        when(orderRepository.save(order)).thenAnswer(inv -> {
            assertEquals("11", order.getChargePostFolio());
            assertEquals("1002", order.getChargePostReservation());
            persisted.add(List.copyOf(order.getChargePostedItems()));
            return order;
        });
        when(ezeeClient.postExtraCharge(eq("1002"), eq("11"), any(), any(), any(), eq("a")))
                .thenAnswer(inv -> {
                    assertEquals(List.of("UNCONFIRMED:a#0"), persisted.get(persisted.size() - 1));
                    return Map.of("status", "ok");
                });
        AssertionError crash = new AssertionError("simulated process stop");
        when(ezeeClient.postExtraCharge(eq("1002"), eq("11"), any(), any(), any(), eq("b")))
                .thenAnswer(inv -> {
                    assertTrue(persisted.contains(List.of("a#0")));
                    assertEquals(List.of("a#0", "UNCONFIRMED:b#1"), persisted.get(persisted.size() - 1));
                    throw crash;
                });

        assertSame(crash, assertThrows(AssertionError.class,
                () -> controller.postCharge("order1", Map.of("room", "106", "folio", "11"), null, null)));
    }

    @Test
    void chargepost_lostVersionBeforeSendDoesNotSendOrSaveAgain() {
        OrderController controller = chargeControllerWithRealPosting();
        Order current = new Order();
        current.setChargePostStatus("FAILED");
        when(orderRepository.findById("order1")).thenReturn(Optional.of(current));
        when(orderRepository.save(order)).thenThrow(new OptimisticLockingFailureException("lost claim"));
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("11", "1002"));

        assertSame(current, controller.postCharge("order1", Map.of("room", "106", "folio", "11"), null, null).getBody());
        verify(orderRepository).save(order);
        verify(ezeeClient, never()).postExtraCharge(any(), any(), any(), any(), any(), any());
    }

    @Test
    void chargepost_failedCheckpointLeavesRecoveryInCharge() {
        OrderController controller = chargeControllerWithRealPosting();
        when(ezeeClient.postRoomQuery(any())).thenReturn(occupants("11", "1002"));
        when(orderRepository.save(order)).thenAnswer(inv -> {
            // Spring Data can bump the in-memory version before the write has succeeded.
            order.setVersion(2L);
            throw new IllegalStateException("checkpoint failed");
        }).thenReturn(order);

        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> controller.postCharge("order1", Map.of("room", "106", "folio", "11"), null, null));
        verify(orderRepository).save(order);
        verify(ezeeClient, never()).postExtraCharge(any(), any(), any(), any(), any(), any());
    }

    private OrderController chargeControllerWithRealPosting() {
        order.setId("order1");
        order.setStatus("DELIVERED");
        order.setChargePostStatus("IN_PROGRESS");
        order.setTotalAmount(1.0);
        order.setItems(List.of(chargeItem("a")));
        lenient().when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(order);
        lenient().when(orderRepository.save(order)).thenReturn(order);
        OrderService service = new OrderService(orderRepository, fcmNotificationService, auditService,
                orderStatusService, menuItemRepository, otherEssentialRepository,
                new EzeeChargePostService(ezeeClient, "FOOD", "ESSENTIAL"),
                ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
        return new OrderController(service, auditService, null);
    }

    private static OrderItem chargeItem(String id) {
        OrderItem item = new OrderItem();
        item.setMenuItemId(id);
        item.setMenuItemName(id);
        item.setPrice(1.0);
        item.setQuantity(1);
        item.setSubtotal(1.0);
        return item;
    }

    private static RoomQueryResult occupants(String... destinations) {
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < destinations.length; i += 2) {
            rows.add(Map.of("masterfolio", destinations[i], "resno", destinations[i + 1]));
        }
        return new RoomQueryResult(Map.of("status", "ok"), rows);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED", "DELIVERED", "CHECKED"})
    void updateOrderStatus_checkedOrderRejectsEveryStatus(String status) {
        Order existing = new Order();
        existing.setStatus("CHECKED");
        lenient().when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig(status, status, "green", false)));
        lenient().when(orderRepository.findById("o1")).thenReturn(Optional.of(existing));
        lenient().when(orderRepository.save(existing)).thenReturn(existing);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> chargeService().updateOrderStatus("o1", status, "admin", null));

        assertEquals("This order was charged to the guest's eZee folio, so its status can't be changed here. "
                + "Remove the charge in eZee first.", ex.getMessage());
        verify(orderRepository, never()).save(any());
        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService, auditService);
    }

    @Test
    void postChargeForOrder_ezeeAccepts_savesQueuedAndSetsChecked() {
        OrderService svc = new OrderService(orderRepository, null, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        existing.setBookingName("Test Guest");

        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(existing);
        when(ezeeChargePostService.post(eq(existing), eq("106"), eq("11"),
                org.mockito.ArgumentMatchers.isNull(), any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setChargePostStatus("QUEUED");
            o.setChargePostRequestId("2805");
            return o;
        });
        when(orderRepository.save(existing)).thenReturn(existing);

        Order result = svc.postChargeForOrder("order1", "106", "11", null, "staff1", false);

        assertEquals("QUEUED", result.getChargePostStatus());
        assertEquals("CHECKED", result.getStatus());
        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(existing);
        calls.verify(inventoryService).syncSales("order1");
    }

    @Test
    void deliveredSendsNoPush() {
        OrderService svc = new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
        Order existing = new Order();
        existing.setId("o1");
        existing.setBookingName("Guest");
        when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig("DELIVERED", "Delivered", "green", false)));
        when(orderRepository.findById("o1")).thenReturn(Optional.of(existing));
        when(orderRepository.save(existing)).thenReturn(existing);

        Order result = svc.updateOrderStatus("o1", "DELIVERED", "staff1", null);

        assertEquals("DELIVERED", result.getStatus());
        org.mockito.Mockito.verifyNoInteractions(fcmNotificationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CHECKED", "checked", " CHECKED "})
    void updateOrderStatus_rejectsCheckedWithoutSaving(String status) {
        OrderService svc = new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
        lenient().when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig("CHECKED", "Checked", "green", false)));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> svc.updateOrderStatus("o1", status, "staff1", null));

        assertEquals("CHECKED is set only by posting a charge", ex.getMessage());
        verify(orderRepository, never()).save(any());
    }

    @Test
    void updateOrderStatus_matchingVersionSaves() {
        OrderService svc = new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
        Order existing = new Order();
        existing.setVersion(4L);
        existing.setBookingName("Guest");
        when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig("DELIVERED", "Delivered", "green", false)));
        when(orderRepository.findById("o1")).thenReturn(Optional.of(existing));
        when(orderRepository.save(existing)).thenReturn(existing);

        assertEquals("DELIVERED", svc.updateOrderStatus("o1", "DELIVERED", "staff1", 4L).getStatus());
    }

    @Test
    void updateOrderStatus_staleVersionHasNoSideEffects() {
        OrderService svc = new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
        Order existing = new Order();
        existing.setVersion(5L);
        when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig("DELIVERED", "Delivered", "green", false)));
        when(orderRepository.findById("o1")).thenReturn(Optional.of(existing));

        assertThrows(com.hostel.ordering.exception.StaleOrderException.class,
                () -> svc.updateOrderStatus("o1", "DELIVERED", "staff1", 4L));
        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(auditService, fcmNotificationService);
    }

    @Test
    void postChargeForOrder_ezeeRejects_savesFailedAndLeavesStatusUnchanged() {
        OrderService svc = new OrderService(orderRepository, null, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        existing.setBookingName("Test Guest");

        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(existing);
        when(ezeeChargePostService.post(eq(existing), eq("106"), eq("11"),
                org.mockito.ArgumentMatchers.isNull(), any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setChargePostStatus("FAILED");
            o.setChargePostError("Room not occupied");
            return o;
        });
        when(orderRepository.save(existing)).thenReturn(existing);

        Order result = svc.postChargeForOrder("order1", "106", "11", null, "staff1", false);

        assertEquals("FAILED", result.getChargePostStatus());
        assertEquals("DELIVERED", result.getStatus());
        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(existing);
        calls.verify(inventoryService).syncSales("order1");
    }

    @Test
    void postChargeForOrder_alreadyQueued_returnsUnchangedWithoutCallingEzee() {
        OrderService svc = new OrderService(orderRepository, null, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("CHECKED");
        existing.setChargePostStatus("QUEUED");
        existing.setChargePostRequestId("2805");

        // claimForChargePost returns null because chargePostStatus is already QUEUED
        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(null);
        when(orderRepository.findById("order1")).thenReturn(java.util.Optional.of(existing));

        Order result = svc.postChargeForOrder("order1", "106", "11", null, "staff1", false);

        // Result should be the existing order without calling eZee
        assertNotNull(result);
        assertEquals("QUEUED", result.getChargePostStatus());
        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService);
        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void postChargeForOrder_unknownOrder_returnsNull() {
        OrderService svc = new OrderService(orderRepository, null, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        when(orderRepository.findById("missing")).thenReturn(java.util.Optional.empty());

        Order result = svc.postChargeForOrder("missing", "106", "11", null, "staff1", false);

        assertNull(result);
    }

    @Test
    void updateOrderStatus_toCancelled_chargeNotQueued_doesNotCallVoid() {
        OrderService svc = new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);

        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");

        when(orderStatusService.getAllStatuses()).thenReturn(List.of(
                new com.hostel.ordering.model.OrderStatusConfig("CANCELLED", "Cancelled", "cancelled", false)));
        when(orderRepository.findById("order1")).thenReturn(java.util.Optional.of(existing));
        when(orderRepository.save(existing)).thenReturn(existing);

        svc.updateOrderStatus("order1", "CANCELLED", "staff1", null);

        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService);
    }

    private OrderService chargeService() {
        return new OrderService(orderRepository, fcmNotificationService, auditService, orderStatusService,
                menuItemRepository, otherEssentialRepository, ezeeChargePostService, ezeeClient, idempotencyService, dormitoryService, inventoryService, kitchenHoursService);
    }

    @Test
    void postChargeForOrder_orderNotDelivered_isRejected() {
        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("CANCELLED");
        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(null);
        when(orderRepository.findById("order1")).thenReturn(Optional.of(existing));

        assertThrows(IllegalArgumentException.class, () -> chargeService().postChargeForOrder("order1", "106", "11", null, "admin", false));
        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService);
    }

    @Test
    void postChargeForOrder_failedPartialCharge_retryInOtherRoomIsRejected() {
        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        existing.setChargePostStatus("FAILED");
        existing.setChargePostRoom("106");
        existing.setChargePostedItems(new ArrayList<>(List.of("a#0")));
        when(orderRepository.claimForChargePost("order1", "107", false)).thenReturn(null);
        when(orderRepository.findById("order1")).thenReturn(Optional.of(existing));

        assertThrows(IllegalArgumentException.class, () -> chargeService().postChargeForOrder("order1", "107", "11", null, "admin", false));
        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService);
    }

    @Test
    void postChargeForOrder_postThrows_marksFailedAndKeepsPostedItems() {
        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        existing.setChargePostedItems(new ArrayList<>(List.of("a#0")));
        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(existing);
        when(ezeeChargePostService.post(eq(existing), eq("106"), eq("11"),
                org.mockito.ArgumentMatchers.isNull(), any())).thenThrow(new RuntimeException("boom"));
        when(orderRepository.save(existing)).thenReturn(existing);

        Order result = chargeService().postChargeForOrder("order1", "106", "11", null, "admin", false);

        assertEquals("FAILED", result.getChargePostStatus());
        assertEquals(List.of("a#0"), result.getChargePostedItems());
        InOrder calls = inOrder(orderRepository, inventoryService);
        calls.verify(orderRepository).save(existing);
        calls.verify(inventoryService).syncSales("order1");
    }

    @Test
    void repriceOrder_overwritesClientSuppliedItemName() {
        OrderItem item = new OrderItem();
        item.setMenuItemId("item1");
        item.setMenuItemName("Room upgrade");
        item.setQuantity(1);
        order.setItems(List.of(item));
        com.hostel.ordering.model.MenuItem menuItem = new com.hostel.ordering.model.MenuItem();
        menuItem.setName("Aloo Paratha");
        menuItem.setPrice(80.0);
        when(menuItemRepository.findById("item1")).thenReturn(Optional.of(menuItem));

        orderService.repriceOrder(order);

        assertEquals("Aloo Paratha", item.getMenuItemName());
    }

    @Test
    void createOrder_unknownDormitory_isRejected() {
        when(dormitoryService.getAllDormitories()).thenReturn(List.of(new com.hostel.ordering.model.Dormitory("8 - Bed Mixed Dorm")));
        com.hostel.ordering.dto.CreateOrderRequest req = new com.hostel.ordering.dto.CreateOrderRequest();
        req.setBookingName("Joy");
        req.setDormitory("Dorm Z");
        req.setItems(new ArrayList<>());

        assertThrows(IllegalArgumentException.class, () -> chargeService().createOrder(req, "GUEST"));
    }

    @Test
    void createOrderTrimsKitchenInstructions() {
        CreateOrderRequest req = validCreateRequest();
        req.setKitchenInstructions("  no sugar  ");

        Order saved = chargeService().createOrder(req, "GUEST");

        verify(orderRepository).save(saved);
        assertEquals("no sugar", saved.getKitchenInstructions());
    }

    @Test
    void createOrderStoresBlankKitchenInstructionsAsNull() {
        CreateOrderRequest req = validCreateRequest();
        req.setKitchenInstructions("   ");

        Order saved = chargeService().createOrder(req, "GUEST");

        verify(orderRepository).save(saved);
        assertNull(saved.getKitchenInstructions());
    }

    @Test
    void createOrderWithoutKitchenInstructionsStoresNull() {
        CreateOrderRequest req = validCreateRequest();

        Order saved = chargeService().createOrder(req, "GUEST");

        verify(orderRepository).save(saved);
        assertNull(saved.getKitchenInstructions());
    }

    @Test
    void guestMenuOrderIsRejectedWhenKitchenIsClosed() {
        stubMenuItem();
        CreateOrderRequest request = createRequest();
        request.getItems().get(0).setType("ESSENTIAL");
        when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(closedKitchenHours()));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> chargeService().createOrder(request, "GUEST", null, false));

        assertEquals("Kitchen is closed. Food can be ordered from 09:00.", error.getMessage());
        verify(orderRepository, never()).save(any());
    }

    @Test
    void guestEssentialsOrderIsAcceptedWhenKitchenIsClosed() {
        CreateOrderRequest request = createRequest();
        request.getItems().get(0).setType("MENU");
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(closedKitchenHours()));
        OtherEssential essential = new OtherEssential();
        essential.setName("Water");
        essential.setPrice(20.0);
        when(menuItemRepository.findById("item1")).thenReturn(Optional.empty());
        when(otherEssentialRepository.findById("item1")).thenReturn(Optional.of(essential));

        Order saved = chargeService().createOrder(request, "GUEST", null, false);

        assertEquals("DRINKS", saved.getItems().get(0).getType());
        verify(orderRepository).save(saved);
        verifyNoInteractions(kitchenHoursRepository);
    }

    @Test
    void staffMenuOrderIsAcceptedWhenKitchenIsClosed() {
        CreateOrderRequest request = validCreateRequest();
        lenient().when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(closedKitchenHours()));

        Order saved = chargeService().createOrder(request, "kitchen-user", null, true);

        assertEquals("MENU", saved.getItems().get(0).getType());
        verify(orderRepository).save(saved);
        verifyNoInteractions(kitchenHoursRepository);
    }

    @Test
    void replayReturnsPreviouslySavedMenuOrderBeforeCheckingKitchenHours() {
        CreateOrderRequest request = new CreateOrderRequest();
        OrderItem item = new OrderItem();
        item.setType("MENU");
        request.setItems(List.of(item));
        order.setItems(request.getItems());
        when(orderRepository.findByIdempotencyKey("key1")).thenReturn(Optional.of(order));
        lenient().when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(closedKitchenHours()));

        assertSame(order, chargeService().createOrder(request, "GUEST", "key1", false));
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(kitchenHoursRepository);
    }

    private KitchenHours closedKitchenHours() {
        return new KitchenHours("kitchen-hours", true, "09:00", "17:00");
    }

    private CreateOrderRequest validCreateRequest() {
        stubMenuItem();
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return createRequest();
    }

    private void stubMenuItem() {
        MenuItem menuItem = new MenuItem();
        menuItem.setName("Tea");
        menuItem.setPrice(100.0);
        when(menuItemRepository.findById("item1")).thenReturn(Optional.of(menuItem));
    }

    private CreateOrderRequest createRequest() {
        OrderItem item = new OrderItem();
        item.setMenuItemId("item1");
        item.setQuantity(1);
        when(dormitoryService.getAllDormitories()).thenReturn(List.of(new Dormitory("Dorm")));

        CreateOrderRequest req = new CreateOrderRequest();
        req.setBookingName("Joy");
        req.setDormitory("Dorm");
        req.setItems(List.of(item));
        return req;
    }

    private Order charged(String id, String status, String chargeStatus) {
        Order o = new Order();
        o.setId(id);
        o.setStatus(status);
        o.setChargePostStatus(chargeStatus);
        return o;
    }

    @Test
    void deleteOrder_withPostedCharge_isRejected() {
        when(orderRepository.findById("o1")).thenReturn(Optional.of(charged("o1", "CHECKED", "QUEUED")));

        assertThrows(IllegalArgumentException.class, () -> chargeService().deleteOrder("o1"));
        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void deleteAllOrders_skipsPendingAndChargedOrders() {
        Order done = charged("done", "DELIVERED", null);
        when(orderRepository.findAll()).thenReturn(List.of(
                done, charged("pending", "ORDERED", null), charged("posted", "CHECKED", "QUEUED")));

        int deleted = chargeService().deleteAllOrders();

        assertEquals(1, deleted);
        org.mockito.Mockito.verify(orderRepository).deleteAll(List.of(done));
    }

    @Test
    void postChargeForOrder_unconfirmedEarlierAttempt_needsAcknowledgement() {
        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        existing.setChargePostStatus("FAILED");
        existing.setChargePostedItems(new ArrayList<>(List.of("UNCONFIRMED:a#0")));
        when(orderRepository.claimForChargePost("order1", "106", false)).thenReturn(null);
        when(orderRepository.findById("order1")).thenReturn(Optional.of(existing));

        assertThrows(com.hostel.ordering.exception.ChargeUnconfirmedException.class,
                () -> chargeService().postChargeForOrder("order1", "106", "11", null, "admin", false));
        org.mockito.Mockito.verifyNoInteractions(ezeeChargePostService);
    }

    @Test
    void postChargeForOrder_acknowledgementIsPassedToTheClaim() {
        Order existing = new Order();
        existing.setId("order1");
        existing.setStatus("DELIVERED");
        when(orderRepository.claimForChargePost("order1", "106", true)).thenReturn(existing);
        when(ezeeChargePostService.post(eq(existing), eq("106"), eq("11"),
                org.mockito.ArgumentMatchers.isNull(), any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setChargePostStatus("QUEUED");
            return o;
        });
        when(orderRepository.save(existing)).thenReturn(existing);

        assertEquals("QUEUED", chargeService().postChargeForOrder("order1", "106", "11", null, "admin", true).getChargePostStatus());
    }
}
