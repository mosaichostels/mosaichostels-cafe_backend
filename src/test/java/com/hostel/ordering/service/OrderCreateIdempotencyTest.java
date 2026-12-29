package com.hostel.ordering.service;

import com.hostel.ordering.dto.CreateOrderRequest;
import com.hostel.ordering.model.Dormitory;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.index.Indexed;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * The key lives on the saved order behind a unique index, so the database - not a separate
 * reservation record - decides which of two same-key requests creates the order.
 */
class OrderCreateIdempotencyTest {

    OrderRepository orderRepository = mock(OrderRepository.class);
    FCMNotificationService fcm = mock(FCMNotificationService.class);
    AuditService audit = mock(AuditService.class);
    DormitoryService dormitories = mock(DormitoryService.class);
    InventoryService inventoryService = mock(InventoryService.class);
    OrderService service;
    CreateOrderRequest request = new CreateOrderRequest();

    @BeforeEach
    void setUp() {
        service = new OrderService(orderRepository, fcm, audit, null, null, null, null, null, null,
                dormitories, inventoryService, mock(KitchenHoursService.class));
        when(dormitories.getAllDormitories()).thenReturn(List.of(new Dormitory("Dorm")));
        request.setBookingName("Joy");
        request.setDormitory("Dorm");
        request.setItems(new ArrayList<>());
        when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void theKeyIsStoredOnTheSavedOrder_behindAUniqueSparseIndex() throws Exception {
        service.createOrder(request, "GUEST", "k1");

        org.mockito.ArgumentCaptor<Order> saved = org.mockito.ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        assertEquals("k1", saved.getValue().getIdempotencyKey());

        Indexed idx = Order.class.getDeclaredField("idempotencyKey").getAnnotation(Indexed.class);
        assertTrue(idx != null && idx.unique() && idx.sparse(), "needs @Indexed(unique = true, sparse = true)");
    }

    @Test
    void replayedCreate_syncsInventory() {
        Order existing = new Order();
        existing.setId("o1");
        when(orderRepository.findByIdempotencyKey("k1")).thenReturn(Optional.of(existing));

        assertSame(existing, service.createOrder(request, "GUEST", "k1"));
        verify(orderRepository, never()).save(any());
        verify(inventoryService).syncSales(existing.getId());
        verifyNoInteractions(fcm);
    }

    @Test
    void ifTwoRequestsRaceTheLoserGetsTheWinnersOrderAndNoSecondNotification() {
        Order winner = new Order();
        winner.setId("o1");
        when(orderRepository.findByIdempotencyKey("k1")).thenReturn(Optional.empty(), Optional.of(winner));
        when(orderRepository.save(any(Order.class))).thenThrow(new DuplicateKeyException("dup"));

        assertSame(winner, service.createOrder(request, "GUEST", "k1"));
        verifyNoInteractions(fcm, inventoryService);
    }

    @Test
    void aFailureAfterTheSaveDoesNotFailTheRequest_soNoRetryIsProvoked() {
        doThrow(new RuntimeException("audit down")).when(audit).logAction(anyString(), anyString());

        Order result = service.createOrder(request, "GUEST", "k1");

        assertEquals("k1", result.getIdempotencyKey());
    }

    @Test
    void noKeyMeansNoLookupAndNothingStored() {
        Order result = service.createOrder(request, "GUEST", null);

        verify(orderRepository, never()).findByIdempotencyKey(anyString());
        assertNull(result.getIdempotencyKey());
    }

    @Test
    void alreadyServedOrderRequiresAdminAndNotifiesAdminOnly() {
        request.setAlreadyServed(true);

        Order result = service.createOrder(request, "admin-user", "record-1", true, true);

        assertEquals("DELIVERED", result.getStatus());
        assertTrue(result.isAlreadyServed());
        verify(fcm).sendOrderPostedNotification(result);
        verify(fcm, never()).sendNewOrderNotification(any());
    }

    @Test
    void alreadyServedRequestFromNonAdminIsDeliveredLive() {
        request.setAlreadyServed(true);

        Order result = service.createOrder(request, "kitchen-user", "record-2", true, false);

        assertEquals("ORDERED", result.getStatus());
        assertFalse(result.isAlreadyServed());
        verify(fcm).sendNewOrderNotification(result);
    }

    @Test
    void guestOrderNotifiesKitchen() {
        Order result = service.createOrder(request, "Guest", "guest-1");

        assertEquals("ORDERED", result.getStatus());
        verify(fcm).sendNewOrderNotification(result);
        verify(fcm, never()).sendOrderPostedNotification(any());
    }

    @Test
    void ordinaryStaffOrderAlsoNotifiesKitchenAndAdmin() {
        Order result = service.createOrder(request, "kitchen-user", "live-1", true);

        assertEquals("ORDERED", result.getStatus());
        verify(fcm).sendNewOrderNotification(result);
    }

    @Test
    void adminCanCreateOneOffFoodLineWithoutCatalogEntry() {
        OrderItem line = customLine("CUSTOM_FOOD", 125.50);
        request.setItems(List.of(line));

        Order result = service.createOrder(request, "admin", "one-off-1", true, true);

        assertEquals("CUSTOM_FOOD", result.getItems().get(0).getType());
        assertEquals(251.0, result.getTotalAmount());
        verify(fcm).sendNewOrderNotification(result);
    }

    @Test
    void kitchenCannotSetOneOffPrice() {
        request.setItems(List.of(customLine("CUSTOM_FOOD", 125.50)));

        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(request, "kitchen", "one-off-2", true, false));
        verify(orderRepository, never()).save(any());
    }

    private static OrderItem customLine(String type, double price) {
        OrderItem line = new OrderItem();
        line.setMenuItemId("custom:74c5ae11-6c91-44ba-b7e9-bf31f2be81e8");
        line.setMenuItemName("Extra snack");
        line.setQuantity(2);
        line.setPrice(price);
        line.setType(type);
        return line;
    }
}
