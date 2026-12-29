package com.hostel.ordering.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class FCMNotificationRecipientTest {

    private static Order orderOf(String... types) {
        List<OrderItem> items = new ArrayList<>();
        for (String t : types) {
            items.add(itemOf(t, null));
        }
        Order order = new Order();
        order.setItems(items);
        return order;
    }

    private static OrderItem itemOf(String type, String category) {
        OrderItem item = new OrderItem();
        item.setType(type);
        item.setCategory(category);
        return item;
    }

    private static Order orderOf(OrderItem... items) {
        Order order = new Order();
        order.setItems(List.of(items));
        return order;
    }

    @Test
    void menuCancellationsGoToAdminKitchenAndLegacyStaffOnceNeverGeneral() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("shared")));
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("admin"), user("shared")));
        when(users.findByRolesContaining("ROLE_KITCHEN")).thenReturn(List.of(user("kitchen")));
        when(users.findByRolesContaining("ROLE_STAFF")).thenReturn(List.of(user("legacy")));
        when(users.findByRolesContaining("ROLE_GENERAL")).thenReturn(List.of());
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        service.sendOrderCancelledNotification(orderOf("MENU"));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, org.mockito.Mockito.times(4)).send(sent.capture());
        assertEquals(Set.of("shared", "admin", "kitchen", "legacy"), tokensOf(sent.getAllValues()));
    }

    @Test
    void newOrderGoesToSameRecipientsAsCancellation() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("sa")));
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("admin")));
        when(users.findByRolesContaining("ROLE_KITCHEN")).thenReturn(List.of(user("kitchen")));
        when(users.findByRolesContaining("ROLE_STAFF")).thenReturn(List.of());
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        service.sendNewOrderNotification(orderOf("MENU"));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, org.mockito.Mockito.times(3)).send(sent.capture());
        assertEquals(Set.of("sa", "admin", "kitchen"), tokensOf(sent.getAllValues()));
    }

    @Test
    void orderPostedGoesOnlyToAdmin() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("sa")));
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("admin")));
        when(users.findByRolesContaining("ROLE_KITCHEN")).thenReturn(List.of(user("kitchen")));
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        service.sendOrderPostedNotification(orderOf("MENU"));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, org.mockito.Mockito.times(2)).send(sent.capture());
        assertEquals(Set.of("sa", "admin"), tokensOf(sent.getAllValues()));
    }

    @Test
    void beveragesOnlyCancellationsGoOnlyToAdmin() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        User admin = user("admin");
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of());
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(admin));
        when(users.findByRolesContaining("ROLE_KITCHEN")).thenReturn(List.of(user("kitchen")));
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        // Legacy type value, current category field: both still route to admin-only.
        service.sendOrderCancelledNotification(orderOf(itemOf("ESSENTIAL", "Beverages")));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm).send(sent.capture());
        assertEquals("admin", tokenOf(sent.getValue()));
    }

    @Test
    void nonBeveragesDrinksStillAlertKitchen() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("sa")));
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("admin")));
        when(users.findByRolesContaining("ROLE_KITCHEN")).thenReturn(List.of(user("kitchen")));
        when(users.findByRolesContaining("ROLE_STAFF")).thenReturn(List.of());
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        // "Drinks" category (hot drinks Kitchen makes), not "Beverages" (pre-packaged).
        service.sendNewOrderNotification(orderOf(itemOf("DRINKS", "Drinks")));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, org.mockito.Mockito.times(3)).send(sent.capture());
        assertEquals(Set.of("sa", "admin", "kitchen"), tokensOf(sent.getAllValues()));
    }

    @Test
    void cancellingAlreadyServedOrderNotifiesAdminOnlyNeverKitchen() throws Exception {
        FirebaseMessaging fcm = mock(FirebaseMessaging.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("sa")));
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("admin")));
        FCMNotificationService service = new FCMNotificationService(fcm, users);

        Order order = orderOf("MENU");
        order.setAlreadyServed(true);
        service.sendOrderCancelledNotification(order);

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, org.mockito.Mockito.times(2)).send(sent.capture());
        assertEquals(Set.of("sa", "admin"), tokensOf(sent.getAllValues()));
    }

    private static User user(String token) {
        User user = new User();
        user.setFcmToken(token);
        return user;
    }

    private static Set<String> tokensOf(List<Message> messages) {
        return messages.stream().map(message -> {
            try {
                return tokenOf(message);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }).collect(java.util.stream.Collectors.toSet());
    }

    // Message exposes no token getter; read the private field rather than send to Firebase.
    private static String tokenOf(Message message) throws ReflectiveOperationException {
        Field f = Message.class.getDeclaredField("token");
        f.setAccessible(true);
        return (String) f.get(message);
    }
}
