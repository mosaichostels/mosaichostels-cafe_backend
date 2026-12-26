package com.hostel.ordering.controller;

import com.hostel.ordering.dto.CreateOrderRequest;
import com.hostel.ordering.dto.StatusUpdateRequest;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.ConfirmTokenService;
import com.hostel.ordering.service.OrderService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/orders")
public class OrderController {

    private static final Set<String> KITCHEN_HOURS_STAFF_ROLES =
            Set.of("ROLE_KITCHEN", "ROLE_GENERAL", "ROLE_ADMIN", "ROLE_SUPERADMIN", "ROLE_STAFF");

    private final OrderService orderService;
    private final AuditService auditService;
    private final ConfirmTokenService confirmTokenService;

    public OrderController(OrderService orderService, AuditService auditService,
            ConfirmTokenService confirmTokenService) {
        this.orderService = orderService;
        this.auditService = auditService;
        this.confirmTokenService = confirmTokenService;
    }

    @PostMapping
    @PreAuthorize("permitAll()")
    public ResponseEntity<Order> createOrder(@Valid @RequestBody CreateOrderRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        // The key is stored on the order itself (unique index), so a retry returns the original
        // order whatever happened to the first response.
        String createdBy = getAuthenticatedUser(authentication);
        boolean staff = authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && authentication.getAuthorities().stream()
                        .anyMatch(authority -> KITCHEN_HOURS_STAFF_ROLES.contains(authority.getAuthority()));
        if (request.isAlreadyServed() && !staff) {
            throw new IllegalArgumentException("Only staff can record an already served order");
        }
        boolean admin = authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && authentication.getAuthorities().stream()
                        .anyMatch(authority -> Set.of("ROLE_ADMIN", "ROLE_SUPERADMIN")
                                .contains(authority.getAuthority()));
        Order created = orderService.createOrder(request, createdBy, idempotencyKey, staff, admin);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'KITCHEN', 'STAFF')")
    public ResponseEntity<Order> getOrder(@PathVariable String id) {
        Order order = orderService.getOrder(id);
        return order != null ? ResponseEntity.ok(order) : ResponseEntity.notFound().build();
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'KITCHEN', 'STAFF')")
    public ResponseEntity<List<Order>> getAllOrders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String dormitory,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Long dateFrom,
            @RequestParam(required = false) Long dateTo,
            @RequestParam(required = false) Long date,
            @RequestParam(required = false, defaultValue = "createdAt_desc") String sort) {
        return ResponseEntity.ok(orderService.getFilteredOrders(
                status, dormitory, search, dateFrom, dateTo, date, sort));
    }

    @PutMapping("/{id}/status")
    // Staff serve the orders, so they mark them delivered or cancelled. Deleting
    // orders and posting charges stay admin-only below.
    @PreAuthorize("hasAnyRole('ADMIN', 'KITCHEN', 'STAFF')")
    public ResponseEntity<Order> updateOrderStatus(@PathVariable String id,
            @RequestBody StatusUpdateRequest payload,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        String status = payload.status();
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("Status parameter cannot be null or empty");
        }

        Order cached = checkIdempotencyCache("order-status:" + id, idempotencyKey, Order.class);
        if (cached != null) {
            return ResponseEntity.ok(cached);
        }

        String updatedBy = getAuthenticatedUser(authentication);
        Order updated = orderService.updateOrderStatus(id, status, updatedBy, payload.expectedVersion());

        if (updated != null) {
            cacheIdempotencyIfPresent("order-status:" + id, idempotencyKey, updated);
        }

        return updated != null ? ResponseEntity.ok(updated) : ResponseEntity.notFound().build();
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<String> deleteOrder(@PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        String cached = checkIdempotencyCache("order-delete:" + id, idempotencyKey, String.class);
        if (cached != null) {
            return ResponseEntity.ok(cached);
        }

        orderService.deleteOrder(id);
        cacheIdempotencyIfPresent("order-delete:" + id, idempotencyKey, "Order deleted successfully");

        return ResponseEntity.ok("Order deleted successfully");
    }

    @DeleteMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<?> deleteOrders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String dormitory,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Long dateFrom,
            @RequestParam(required = false) Long dateTo,
            @RequestParam(required = false) Long date,
            @RequestParam(required = false, defaultValue = "false") boolean all,
            @RequestParam(required = false) String confirmToken,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        // A blank value is not a filter: it matches every order, so "?status=" used to slip past
        // this guard and wipe the table without the delete-all confirmation.
        boolean hasFilter = hasText(status) || hasText(dormitory) || hasText(search)
                || dateFrom != null || dateTo != null || date != null;
        if (!all && !hasFilter) {
            throw new IllegalArgumentException("Must specify at least one filter or set all=true");
        }
        if (all && hasFilter) {
            throw new IllegalArgumentException("all=true cannot be combined with filters");
        }

        String cached = checkIdempotencyCache("orders-bulk", idempotencyKey, String.class);
        if (cached != null) {
            return ResponseEntity.ok(cached);
        }

        String auditedBy = getAuthenticatedUser(authentication);
        // Every bulk delete - delete-all or a filter broad enough to match everything (dateFrom=0) -
        // needs the server-issued token, so a single request can never wipe history unconfirmed.
        String scope = "delete-orders:" + auditedBy;
        if (confirmToken == null || confirmToken.isEmpty()) {
            Map<String, Object> response = new java.util.HashMap<>();
            response.put("error", "Confirmation required for bulk delete");
            response.put("requiresConfirmation", true);
            response.put("confirmToken", confirmTokenService.issue(scope));
            response.put("tokenExpiry", System.currentTimeMillis() + confirmTokenService.ttlMs());
            return ResponseEntity.status(400).body(response);
        }
        if (!confirmTokenService.consume(scope, confirmToken)) {
            throw new IllegalArgumentException("Confirmation token expired or invalid");
        }

        String result;
        if (all) {
            int deleted = orderService.deleteAllOrders();
            auditService.logAction("DELETE_ALL_ORDERS",
                    "Admin cleared orders - User: " + auditedBy + ", deleted: " + deleted);
            result = "Deleted " + deleted + " orders (pending and charged orders are kept)";
        } else {
            int deleted = orderService.deleteFilteredOrders(status, dormitory, search, dateFrom, dateTo, date);
            String filterDetails = String.format("Deleted %d filtered orders - User: %s, Filters: status=%s, dormitory=%s, search=%s, dateFrom=%s, dateTo=%s, date=%s",
                    deleted, auditedBy, status, dormitory, search, dateFrom, dateTo, date);
            auditService.logAction("ORDERS_FILTERED_DELETED", filterDetails);
            result = "Deleted " + deleted + " orders (pending and charged orders are kept)";
        }

        cacheIdempotencyIfPresent("orders-bulk", idempotencyKey, result);
        return ResponseEntity.ok(result);
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    @PostMapping("/{id}/chargepost")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Order> postCharge(@PathVariable String id,
            @RequestBody Map<String, String> payload,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        String room = payload.get("room");
        if (room == null || room.isBlank()) {
            throw new IllegalArgumentException("Room parameter cannot be null or empty");
        }

        String folio = payload.get("folio");
        Order cached = hasText(folio)
                ? checkIdempotencyCache("chargepost:" + id, idempotencyKey, Order.class)
                : null;
        if (cached != null) {
            return ResponseEntity.ok(cached);
        }

        String updatedBy = getAuthenticatedUser(authentication);
        boolean acknowledged = "true".equalsIgnoreCase(payload.get("acknowledgeUnconfirmed"));
        Order result = orderService.postChargeForOrder(id, room, folio, payload.get("reservation"),
                updatedBy, acknowledged);

        if (result != null) {
            cacheIdempotencyIfPresent("chargepost:" + id, idempotencyKey, result);
        }

        return result != null ? ResponseEntity.ok(result) : ResponseEntity.notFound().build();
    }

    @GetMapping("/{id}/ezee-candidates")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<List<Map<String, String>>> searchEzeeCandidates(
            @PathVariable String id,
            @RequestParam(required = false) String name) {
        return ResponseEntity.ok(orderService.searchEzeeCandidates(name));
    }

    // The client's key is namespaced by operation (and target id): one key reused across two
    // different calls must never replay the first call's result as the second's.
    private <T> T checkIdempotencyCache(String operation, String idempotencyKey, Class<T> type) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            return orderService.getIdempotencyResult(operation + ":" + idempotencyKey, type);
        }
        return null;
    }

    private void cacheIdempotencyIfPresent(String operation, String idempotencyKey, Object result) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            orderService.cacheIdempotencyResult(operation + ":" + idempotencyKey, result);
        }
    }

    String getAuthenticatedUser(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return "GUEST";
        }
        String name = authentication.getName();
        return "anonymousUser".equals(name) ? "GUEST" : name;
    }
}
