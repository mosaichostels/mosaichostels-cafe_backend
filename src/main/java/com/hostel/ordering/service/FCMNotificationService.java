package com.hostel.ordering.service;

import com.google.firebase.messaging.*;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class FCMNotificationService {

    private static final Logger logger = LoggerFactory.getLogger(FCMNotificationService.class);
    private final FirebaseMessaging firebaseMessaging;
    private final UserRepository userRepository;

    public FCMNotificationService(FirebaseMessaging firebaseMessaging, UserRepository userRepository) {
        this.firebaseMessaging = firebaseMessaging;
        this.userRepository = userRepository;
    }

    @Async
    public void sendNewOrderNotification(Order order) {
        try {
            String orderId = order.getId() != null ? order.getId() : "UNKNOWN";
            String bookingName = order.getBookingName() != null ? order.getBookingName() : "Guest";
            Double totalAmount = order.getTotalAmount() != null ? order.getTotalAmount() : 0.0;

            String title = "New Order Received";
            String dorm = order.getDormitory() != null && !order.getDormitory().isBlank() ? order.getDormitory() : "-";
            String body = bookingName + " · " + dorm + " · ₹" + String.format(java.util.Locale.US, "%.2f", totalAmount);

            for (String token : recipientTokens(order)) {
                Message message = buildPush(token, "NEW_ORDER", orderId, bookingName, title, body);
                logger.info("FCM new-order sent: {}", firebaseMessaging.send(message));
            }
        } catch (Exception e) {
            logger.error("Failed to send new-order FCM", e);
        }
    }

    @Async
    public void sendOrderPostedNotification(Order order) {
        try {
            String orderId = order.getId() != null ? order.getId() : "UNKNOWN";
            String bookingName = order.getBookingName() != null ? order.getBookingName() : "Guest";

            String title = "Order Posted";
            String body = "Order " + shortId(orderId) + " for " + bookingName + " recorded as delivered";

            for (String token : adminTokens()) {
                Message message = buildPush(token, "ORDER_POSTED", orderId, bookingName, title, body);
                logger.info("FCM order-posted sent: {}", firebaseMessaging.send(message));
            }
        } catch (Exception e) {
            logger.error("Failed to send order-posted FCM", e);
        }
    }

    @Async
    public void sendOrderCancelledNotification(Order order) {
        try {
            String orderId = order.getId() != null ? order.getId() : "UNKNOWN";
            String bookingName = order.getBookingName() != null ? order.getBookingName() : "Guest";

            String title = "Order Cancelled";
            String body = "Order " + shortId(orderId) + " for " + bookingName + " was cancelled";

            // Already-served orders were never live for Kitchen to act on; cancelling one is
            // an admin-side correction, same audience as ORDER_POSTED.
            Set<String> tokens = order.isAlreadyServed() ? adminTokens() : recipientTokens(order);
            for (String token : tokens) {
                Message message = buildPush(token, "ORDER_CANCELLED", orderId, bookingName, title, body);
                logger.info("FCM cancellation sent: {}", firebaseMessaging.send(message));
            }
        } catch (Exception e) {
            logger.error("Failed to send cancellation FCM", e);
        }
    }

    private Message buildPush(String token, String type, String orderId, String customerName,
                              String title, String body) {
        return Message.builder()
                .setToken(token)
                .setAndroidConfig(AndroidConfig.builder()
                        .setPriority(AndroidConfig.Priority.HIGH)
                        .setTtl(3600 * 1000L)
                        .build())
                .putData("type", type)
                .putData("orderId", orderId)
                .putData("customerName", customerName)
                .putData("title", title)
                .putData("body", body)
                .build();
    }

    private Set<String> adminTokens() {
        Set<String> tokens = new LinkedHashSet<>();
        for (String role : List.of("ROLE_SUPERADMIN", "ROLE_ADMIN")) {
            for (User user : userRepository.findByRolesContaining(role)) {
                if (user.getFcmToken() != null && !user.getFcmToken().isBlank()) {
                    tokens.add(user.getFcmToken());
                }
            }
        }
        return tokens;
    }

    private static final String BEVERAGES_CATEGORY = "Beverages";

    // Beverages are pre-packaged (no prep), so an order of only Beverages skips Kitchen.
    // Any other drink (hot drinks Kitchen makes, or any food) still alerts Kitchen as usual.
    private Set<String> recipientTokens(Order order) {
        List<OrderItem> items = order.getItems();
        boolean beveragesOnly = items != null && !items.isEmpty()
                && items.stream().allMatch(i ->
                        (OrderItem.isDrinks(i.getType()) || OrderItem.isCustomDrinks(i.getType()))
                                && BEVERAGES_CATEGORY.equals(i.getCategory()));
        List<String> roles = beveragesOnly
                ? List.of("ROLE_SUPERADMIN", "ROLE_ADMIN")
                : List.of("ROLE_SUPERADMIN", "ROLE_ADMIN", "ROLE_KITCHEN", "ROLE_STAFF");
        Set<String> tokens = new LinkedHashSet<>();
        for (String role : roles) {
            for (User user : userRepository.findByRolesContaining(role)) {
                if (user.getFcmToken() != null && !user.getFcmToken().isBlank()) {
                    tokens.add(user.getFcmToken());
                }
            }
        }
        return tokens;
    }

    /** Same short id every client shows: the last 6 characters, which are the part of an ObjectId that differs between orders placed close together. */
    static String shortId(String id) {
        if (id == null) return "#?";
        return "#" + (id.length() > 6 ? id.substring(id.length() - 6) : id).toUpperCase(java.util.Locale.ROOT);
    }

    public boolean sendNotificationToToken(String token, String title, String body, java.util.Map<String, String> data) {
        if (token == null || token.isBlank()) {
            logger.warn("⚠️ FCM token is null or blank, skipping notification");
            return false;
        }
        try {
            Message.Builder messageBuilder = Message.builder()
                    .setToken(token)
                    .putData("title", title)
                    .putData("body", body);

            if (data != null && !data.isEmpty()) {
                for (java.util.Map.Entry<String, String> entry : data.entrySet()) {
                    messageBuilder.putData(entry.getKey(), entry.getValue());
                }
            }

            AndroidConfig androidConfig = AndroidConfig.builder()
                    .setPriority(AndroidConfig.Priority.HIGH)
                    .setTtl(3600 * 1000L)
                    .build();

            Message message = messageBuilder
                    .setAndroidConfig(androidConfig)
                    .build();

            String response = firebaseMessaging.send(message);
            logger.info("✅ FCM notification sent to token: {}", response);
            return true;
        } catch (FirebaseMessagingException e) {
            logger.error("❌ Failed to send FCM notification to token: {}", e.getMessage());
            return false;
        }
    }
}
