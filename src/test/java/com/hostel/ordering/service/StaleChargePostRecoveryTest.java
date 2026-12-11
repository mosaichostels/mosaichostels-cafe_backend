package com.hostel.ordering.service;

import com.hostel.ordering.model.Order;
import com.hostel.ordering.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.OptimisticLockingFailureException;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class StaleChargePostRecoveryTest {

    @Test
    void recoveryPreservesTheRecordedDestinationAndExactInFlightLine() {
        OrderRepository repo = mock(OrderRepository.class);
        AuditService audit = mock(AuditService.class);
        InventoryService inventory = mock(InventoryService.class);
        Order stuck = new Order();
        stuck.setId("o1");
        stuck.setChargePostStatus("IN_PROGRESS");
        stuck.setChargePostFolio("11");
        stuck.setChargePostReservation("1002");
        stuck.setChargePostedItems(List.of("a#0", "UNCONFIRMED:b#1"));
        when(repo.findStaleChargePosts(anyLong())).thenReturn(List.of(stuck));
        OrderService svc = new OrderService(repo, null, audit, null, null, null, null, null, null, null,
                inventory, mock(KitchenHoursService.class));

        svc.recoverStaleChargePosts();

        assertEquals("FAILED", stuck.getChargePostStatus());
        assertEquals("11", stuck.getChargePostFolio());
        assertEquals("1002", stuck.getChargePostReservation());
        assertEquals(List.of("a#0", "UNCONFIRMED:b#1"), stuck.getChargePostedItems());
        InOrder calls = inOrder(repo, inventory);
        calls.verify(repo).save(stuck);
        calls.verify(inventory).syncSales("o1");
    }

    @Test
    void anOrderStuckInProgressBecomesUnconfirmedFailedInsteadOfDeadEnd() {
        OrderRepository repo = mock(OrderRepository.class);
        AuditService audit = mock(AuditService.class);
        InventoryService inventory = mock(InventoryService.class);
        Order stuck = new Order();
        stuck.setId("o1");
        stuck.setChargePostStatus("IN_PROGRESS");
        stuck.setChargePostedItems(new ArrayList<>(List.of("a#0")));
        when(repo.findStaleChargePosts(anyLong())).thenReturn(List.of(stuck));
        OrderService svc = new OrderService(repo, null, audit, null, null, null, null, null, null, null,
                inventory, mock(KitchenHoursService.class));

        svc.recoverStaleChargePosts();

        assertEquals("FAILED", stuck.getChargePostStatus());
        assertTrue(stuck.getChargePostedItems().contains("a#0"));
        assertTrue(stuck.getChargePostedItems().stream().anyMatch(i -> i.startsWith("UNCONFIRMED:")));
        verify(repo).save(stuck);
        verify(audit).logAction(eq("ORDER_CHARGEPOST_INTERRUPTED"), contains("o1"));
    }

    @Test
    void recoverySkipsInventoryWhenTheSaveLosesTheVersionRace() {
        OrderRepository repo = mock(OrderRepository.class);
        AuditService audit = mock(AuditService.class);
        InventoryService inventory = mock(InventoryService.class);
        Order stuck = new Order();
        stuck.setId("o1");
        when(repo.findStaleChargePosts(anyLong())).thenReturn(List.of(stuck));
        when(repo.save(stuck)).thenThrow(new OptimisticLockingFailureException("version changed"));
        OrderService svc = new OrderService(repo, null, audit, null, null, null, null, null, null, null,
                inventory, mock(KitchenHoursService.class));

        svc.recoverStaleChargePosts();

        verify(repo).save(stuck);
        verifyNoInteractions(inventory, audit);
    }
}
