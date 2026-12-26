package com.hostel.ordering.ezee;

import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EzeeChargePostServiceTest {

    @Mock
    EzeeClient ezeeClient;

    @Mock
    HttpClient httpClient;

    @Mock
    HttpResponse<String> httpResponse;

    private EzeeChargePostService service;

    private Order post(Order order, String room) {
        return service.post(order, room, "8", null, ignored -> {});
    }

    private Order sampleOrder() {
        Order order = new Order();
        order.setId("order123");
        order.setBookingName("Denial Mark");
        order.setDormitory("8 - Bed Mixed Dorm");
        order.setUpdatedBy("staff1");
        order.setTotalAmount(250.0);
        OrderItem item = new OrderItem();
        item.setMenuItemName("Aloo Paratha");
        item.setPrice(80.0);
        item.setQuantity(2);
        item.setSubtotal(160.0);
        order.setItems(List.of(item));
        return order;
    }

    // roomquery scoped to a single room returns rows with no "room" tag —
    // occupancy is per-bed via masterfolio/resno, not a repeated room field.
    private Map<String, String> occupantRow(String masterfolio, String resno) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("masterfolio", masterfolio);
        row.put("resno", resno);
        return row;
    }

    @Test
    void post_roomHasSingleOccupant_extraChargeSucceeds_marksQueued() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Order order = sampleOrder();
        // Set menuItemId for the test item
        order.getItems().get(0).setMenuItemId("item-aloo-paratha");

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        Map<String, String> extraChargeResponse = new LinkedHashMap<>();
        extraChargeResponse.put("status", "ok");
        extraChargeResponse.put("msg", "Extra charge is added successfully");
        // Now expects qty="2" (the actual quantity) not "1"
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("FOOD1"), eq("80.00"), eq("2"), any()))
                .thenReturn(extraChargeResponse);

        Order result = post(order, "106");

        assertEquals("QUEUED", result.getChargePostStatus());
        assertEquals("106", result.getChargePostRoom());
        assertEquals("8", result.getChargePostFolio());
        assertNull(result.getChargePostError());
        assertNotNull(result.getChargePostAt());
        // Should have posted the item (tracked by menuItemId + cart position)
        assertTrue(result.getChargePostedItems().contains("item-aloo-paratha#0"));
    }

    @Test
    void oneOffEssentialUsesEssentialChargeCode() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = sampleOrder();
        OrderItem line = order.getItems().get(0);
        line.setMenuItemId("custom:74c5ae11-6c91-44ba-b7e9-bf31f2be81e8");
        line.setType("CUSTOM_ESSENTIAL");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(Map.of("status", "ok"), List.of(occupantRow("8", "1001"))));
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("ESSENTIAL1"), eq("80.00"), eq("2"), any()))
                .thenReturn(Map.of("status", "ok"));

        assertEquals("QUEUED", post(order, "106").getChargePostStatus());
    }

    @Test
    void post_mixedCart_postsMenuAndEssentialAsSeparateCharges_marksQueued() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Order order = sampleOrder();
        order.getItems().get(0).setMenuItemId("item-aloo-paratha");

        OrderItem essential = new OrderItem();
        essential.setMenuItemId("item-toothbrush");
        essential.setMenuItemName("Toothbrush");
        essential.setPrice(90.0);
        essential.setQuantity(1);
        essential.setSubtotal(90.0);
        essential.setType("ESSENTIAL");
        order.setItems(List.of(order.getItems().get(0), essential));

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");
        // Menu item posts with qty="2" (its actual quantity)
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("FOOD1"), eq("80.00"), eq("2"), any()))
                .thenReturn(ok);
        // Essential item posts with qty="1"
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("ESSENTIAL1"), eq("90.00"), eq("1"), any()))
                .thenReturn(ok);

        Order result = post(order, "106");

        assertEquals("QUEUED", result.getChargePostStatus());
        assertNull(result.getChargePostError());
        // Both items should be tracked in postedItems
        assertTrue(result.getChargePostedItems().containsAll(List.of("item-aloo-paratha#0", "item-toothbrush#1")));
    }

    @Test
    void post_essentialItemWithoutChargeIdConfigured_marksFailed() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "");

        Order order = sampleOrder();
        OrderItem essential = new OrderItem();
        essential.setMenuItemName("Toothbrush");
        essential.setQuantity(1);
        essential.setSubtotal(90.0);
        essential.setType("ESSENTIAL");
        order.setItems(List.of(essential));

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        Order result = post(order, "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertTrue(result.getChargePostError().contains("Essential charge id not configured"));
    }

    @Test
    void post_roomqueryFails_marksFailedWithoutCallingExtraCharge() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "error");
        roomqueryResponse.put("msg", "Room not occupied");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of()));

        Order order = sampleOrder();
        EzeeChargePostService.SelectedGuestException ex = assertThrows(EzeeChargePostService.SelectedGuestException.class,
                () -> post(order, "106"));

        assertEquals("FAILED", order.getChargePostStatus());
        assertEquals("The selected guest is no longer in room 106. Search again.", ex.getMessage());
        assertEquals(ex.getMessage(), order.getChargePostError());
        assertNull(order.getChargePostRequestId());
        verify(ezeeClient, org.mockito.Mockito.never()).postExtraCharge(any(), any(), any(), any(), any(), any());
    }

    @Test
    void post_noOccupantForRoom_marksFailed() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of()));

        Order order = sampleOrder();
        EzeeChargePostService.SelectedGuestException ex = assertThrows(EzeeChargePostService.SelectedGuestException.class,
                () -> post(order, "106"));

        assertEquals("FAILED", order.getChargePostStatus());
        assertEquals("The selected guest is no longer in room 106. Search again.", ex.getMessage());
        assertEquals(ex.getMessage(), order.getChargePostError());
    }

    @Test
    void post_ezeeReturnsExtraChargeError_marksFailed() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        Map<String, String> extraChargeResponse = new LinkedHashMap<>();
        extraChargeResponse.put("status", "error");
        extraChargeResponse.put("msg", "Charge Id is missing for booking 1001");
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("FOOD1"), eq("80.00"), eq("2"), any()))
                .thenReturn(extraChargeResponse);

        Order result = post(sampleOrder(), "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertEquals("Aloo Paratha: Charge Id is missing for booking 1001", result.getChargePostError());
        assertEquals("106", result.getChargePostRoom());
        assertEquals("8", result.getChargePostFolio());
    }

    @Test
    void post_orderHasNullTotalAmount_marksFailedWithoutCallingEzee() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = sampleOrder();
        order.setTotalAmount(null);

        Order result = post(order, "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertEquals("Order has no total amount", result.getChargePostError());
        assertNull(result.getChargePostRequestId());
        verifyNoInteractions(ezeeClient);
    }

    @Test
    void post_orderAlreadyQueued_returnsUnchangedWithoutCallingEzee() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = sampleOrder();
        order.setChargePostStatus("QUEUED");
        order.setChargePostRequestId("2805");

        Order result = post(order, "106");

        assertSame(order, result);
        assertEquals("QUEUED", result.getChargePostStatus());
        assertEquals("2805", result.getChargePostRequestId());
        verifyNoInteractions(ezeeClient);
    }

    @Test
    void post_selectedFolioHasMultipleReservations_marksFailedAsAmbiguous() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(
                        occupantRow("8", "1001"),
                        occupantRow("8", "1002"))));

        Order result = post(sampleOrder(), "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertTrue(result.getChargePostError().contains("multiple occupants"));
    }

    @Test
    void post_retryAfterPartialFailure_skipsAlreadyPostedItemAndOnlyRetriesFailedOne() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Order order = sampleOrder();
        order.getItems().get(0).setMenuItemId("item-aloo-paratha");

        OrderItem essential = new OrderItem();
        essential.setMenuItemId("item-toothbrush");
        essential.setMenuItemName("Toothbrush");
        essential.setPrice(90.0);
        essential.setQuantity(1);
        essential.setSubtotal(90.0);
        essential.setType("ESSENTIAL");
        order.setItems(List.of(order.getItems().get(0), essential));
        // Simulate a prior attempt where the menu item already posted
        // successfully and the essential item failed.
        order.setChargePostStatus("FAILED");
        order.setChargePostedItems(new java.util.ArrayList<>(List.of("item-aloo-paratha#0")));

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("ESSENTIAL1"), eq("90.00"), eq("1"), any()))
                .thenReturn(ok);

        Order result = post(order, "106");

        assertEquals("QUEUED", result.getChargePostStatus());
        assertTrue(result.getChargePostedItems().containsAll(List.of("item-aloo-paratha#0", "item-toothbrush#1")));
        // item-aloo-paratha already succeeded on the prior attempt — must not be posted again.
        org.mockito.Mockito.verify(ezeeClient, org.mockito.Mockito.never())
                .postExtraCharge(any(), any(), eq("FOOD1"), eq("80.00"), eq("2"), any());
    }

    @Test
    void voidPost_recordsManualRemovalInstructionWithoutCallingEzee() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = sampleOrder();
        order.setChargePostStatus("QUEUED");
        order.setChargePostFolio("8");

        Order result = service.voidPost(order);

        assertEquals("QUEUED", result.getChargePostStatus());
        assertTrue(result.getChargePostError().contains("Food Charge"));
        assertTrue(result.getChargePostError().contains("8"));
        verifyNoInteractions(ezeeClient);
    }

    // Test to verify eZee AddExtraCharge API accepts and handles qty > 1
    @Test
    void post_itemWithQtyGreaterThanOne_postWithActualQuantity() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Order order = new Order();
        order.setId("order456");
        order.setBookingName("Test Guest");
        order.setDormitory("Dorm A");
        order.setUpdatedBy("staff1");
        order.setTotalAmount(450.0);

        // Item with qty=3, subtotal=150.0 (50 per unit)
        OrderItem item = new OrderItem();
        item.setMenuItemId("item-egg-boiled");
        item.setMenuItemName("Egg Boiled");
        item.setPrice(50.0);
        item.setQuantity(3);
        item.setSubtotal(150.0);
        item.setType("MENU");
        order.setItems(List.of(item));

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("8", "1001"))));

        // Verify that postExtraCharge is called with qty="3", not "1"
        Map<String, String> extraChargeResponse = new LinkedHashMap<>();
        extraChargeResponse.put("status", "ok");
        extraChargeResponse.put("msg", "Extra charge added successfully");
        when(ezeeClient.postExtraCharge(eq("1001"), eq("8"), eq("FOOD1"), eq("50.00"), eq("3"), any()))
                .thenReturn(extraChargeResponse);

        Order result = post(order, "106");

        assertEquals("QUEUED", result.getChargePostStatus());
        assertEquals("106", result.getChargePostRoom());
        assertEquals("8", result.getChargePostFolio());
        assertNull(result.getChargePostError());

        // Verify eZee was called with the actual quantity
        org.mockito.Mockito.verify(ezeeClient)
                .postExtraCharge(eq("1001"), eq("8"), eq("FOOD1"), eq("50.00"), eq("3"), any());
    }

    @Test
    void post_multipleItemsSameType_eachPostedSeparatelyWithOwnQty() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");

        Order order = new Order();
        order.setId("order789");
        order.setBookingName("Multi Item Guest");
        order.setDormitory("Dorm B");
        order.setUpdatedBy("staff2");
        order.setTotalAmount(400.0);

        // Two menu items with different quantities
        OrderItem item1 = new OrderItem();
        item1.setMenuItemId("item-aloo-paratha");
        item1.setMenuItemName("Aloo Paratha");
        item1.setPrice(60.0);
        item1.setQuantity(2);
        item1.setSubtotal(120.0);
        item1.setType("MENU");

        OrderItem item2 = new OrderItem();
        item2.setMenuItemId("item-tea");
        item2.setMenuItemName("Tea");
        item2.setPrice(20.0);
        item2.setQuantity(4);
        item2.setSubtotal(80.0);
        item2.setType("MENU");

        order.setItems(List.of(item1, item2));

        Map<String, String> roomqueryResponse = new LinkedHashMap<>();
        roomqueryResponse.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(roomqueryResponse, List.of(occupantRow("9", "2002"))));

        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");

        // Verify each item is posted separately with unit price × qty
        when(ezeeClient.postExtraCharge(eq("2002"), eq("9"), eq("FOOD1"), eq("60.00"), eq("2"), any()))
                .thenReturn(ok);
        when(ezeeClient.postExtraCharge(eq("2002"), eq("9"), eq("FOOD1"), eq("20.00"), eq("4"), any()))
                .thenReturn(ok);

        Order result = service.post(order, "107", "9", null, ignored -> {});

        assertEquals("QUEUED", result.getChargePostStatus());
        assertNull(result.getChargePostError());

        // Verify both items were posted with correct unit prices and quantities
        org.mockito.Mockito.verify(ezeeClient)
                .postExtraCharge(eq("2002"), eq("9"), eq("FOOD1"), eq("60.00"), eq("2"), any());
        org.mockito.Mockito.verify(ezeeClient)
                .postExtraCharge(eq("2002"), eq("9"), eq("FOOD1"), eq("20.00"), eq("4"), any());
    }

    private Order orderWithOneItem() {
        Order order = sampleOrder();
        order.getItems().get(0).setMenuItemId("aloo");
        return order;
    }

    private void roomHas(String folio, String resno) {
        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");
        when(ezeeClient.postRoomQuery(any()))
                .thenReturn(new RoomQueryResult(ok, List.of(occupantRow(folio, resno))));
    }

    @Test
    void post_noReplyFromEzee_marksOutcomeUnconfirmedAndStops() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        roomHas("8", "1001");
        when(ezeeClient.postExtraCharge(any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("timeout"));

        Order result = post(order, "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertTrue(result.getChargePostedItems().contains("UNCONFIRMED:aloo#0"), result.getChargePostedItems().toString());
        assertTrue(result.getChargePostError().contains("folio"), result.getChargePostError());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"unexpected\":true}", "{\"Errors\":[]}", "{\"Error\":[{}]}", "not JSON"})
    void post_unknownAddExtraChargeResponse_marksOutcomeUnconfirmed(String body) throws Exception {
        EzeeClient client = spy(clientReturningChargeResponse(body));
        doReturn(new RoomQueryResult(Map.of("status", "ok"), List.of(occupantRow("8", "1001"))))
                .when(client).postRoomQuery(any());
        service = new EzeeChargePostService(client, "FOOD1", "ESSENTIAL1");

        Order result = post(orderWithOneItem(), "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertEquals(List.of("UNCONFIRMED:aloo#0"), result.getChargePostedItems());
        assertTrue(result.getChargePostError().contains("no reply from eZee - it may already be on the folio"));
        verify(httpClient).send(any(), any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"Errors\":[{\"ErrorCode\":\"0\"}],\"Success\":{\"SuccessMsg\":\"x\"}} | ok | x",
            "{\"Error\":[{\"ErrorCode\":\"101\",\"ErrorMessage\":\"bad\"}]} | error | bad"
    })
    void postExtraCharge_parsesKnownResponses(String body, String status, String message) throws Exception {
        EzeeClient client = clientReturningChargeResponse(body);

        assertEquals(Map.of("status", status, "msg", message),
                client.postExtraCharge("1001", "8", "FOOD1", "80.00", "2", "Aloo Paratha"));
    }

    private EzeeClient clientReturningChargeResponse(String body) throws Exception {
        EzeeClient client = new EzeeClient("http://unused.invalid", "http://unused.invalid", "a", "h", false);
        ReflectionTestUtils.setField(client, "httpClient", httpClient);
        when(httpClient.<String>send(any(), any())).thenReturn(httpResponse);
        when(httpResponse.body()).thenReturn(body);
        return client;
    }

    @Test
    void post_acknowledgedRetryAfterUnconfirmed_postsTheItemAndClearsTheMarker() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        order.setChargePostFolio("8");
        order.setChargePostReservation("1001");
        order.setChargePostedItems(new java.util.ArrayList<>(List.of("UNCONFIRMED:aloo#0")));
        roomHas("8", "1001");
        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");
        when(ezeeClient.postExtraCharge(any(), any(), any(), any(), any(), any())).thenReturn(ok);

        Order result = post(order, "106");

        assertEquals("QUEUED", result.getChargePostStatus());
        assertEquals(List.of("aloo#0"), result.getChargePostedItems());
    }

    @Test
    void post_partialRetryWhereRoomNowBelongsToAnotherReservation_isStopped() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        OrderItem second = new OrderItem();
        second.setMenuItemId("tea");
        second.setMenuItemName("Tea");
        second.setPrice(20.0);
        second.setQuantity(1);
        second.setSubtotal(20.0);
        order.setItems(List.of(order.getItems().get(0), second));
        order.setChargePostFolio("8");
        order.setChargePostReservation("1001");
        order.setChargePostedItems(new java.util.ArrayList<>(List.of("aloo#0")));
        roomHas("8", "2002");

        EzeeChargePostService.SelectedGuestException ex = assertThrows(EzeeChargePostService.SelectedGuestException.class,
                () -> post(order, "106"));

        assertEquals("FAILED", order.getChargePostStatus());
        assertEquals("The selected guest is no longer in room 106. Search again.", ex.getMessage());
        verify(ezeeClient, org.mockito.Mockito.never()).postExtraCharge(any(), any(), any(), any(), any(), any());
    }

    @Test
    void post_recordsTheReservationAlongsideTheFolio() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        roomHas("8", "1001");
        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("status", "ok");
        when(ezeeClient.postExtraCharge(any(), any(), any(), any(), any(), any())).thenReturn(ok);

        Order result = post(order, "106");

        assertEquals("1001", result.getChargePostReservation());
    }

    @Test
    void post_anyExceptionAfterTheSend_isTreatedAsUnconfirmed() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        roomHas("8", "1001");
        // e.g. a malformed reply blowing up in parsing - the charge may still have been recorded
        when(ezeeClient.postExtraCharge(any(), any(), any(), any(), any(), any()))
                .thenThrow(new NullPointerException("empty body"));

        Order result = post(order, "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertTrue(result.getChargePostedItems().contains("UNCONFIRMED:aloo#0"), result.getChargePostedItems().toString());
    }

    @Test
    void post_acknowledgedRetryThatFailsAgain_keepsTheUnconfirmedMarker() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        Order order = orderWithOneItem();
        order.setChargePostFolio("8");
        order.setChargePostReservation("1001");
        order.setChargePostedItems(new java.util.ArrayList<>(List.of("UNCONFIRMED:interrupted")));
        roomHas("8", "1001");
        when(ezeeClient.postExtraCharge(any(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("boom"));

        Order result = post(order, "106");

        assertTrue(result.getChargePostedItems().stream().anyMatch(i -> i.startsWith("UNCONFIRMED:")),
                result.getChargePostedItems().toString());
    }

    @Test
    void post_stopsSendingOnceItsTimeBudgetIsSpent_soRecoveryCannotRaceIt() {
        service = new EzeeChargePostService(ezeeClient, "FOOD1", "ESSENTIAL1");
        service.setPostBudgetMs(-1);
        Order order = orderWithOneItem();
        roomHas("8", "1001");

        Order result = post(order, "106");

        assertEquals("FAILED", result.getChargePostStatus());
        assertTrue(result.getChargePostError().contains("time budget"), result.getChargePostError());
        org.mockito.Mockito.verify(ezeeClient, org.mockito.Mockito.never())
                .postExtraCharge(any(), any(), any(), any(), any(), any());
    }
}
