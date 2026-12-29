package com.hostel.ordering.service;

import com.hostel.ordering.dto.CreateOrderRequest;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.OrderItem;
import com.hostel.ordering.model.OrderStatusConfig;
import com.hostel.ordering.repository.MenuItemRepository;
import com.hostel.ordering.repository.OrderRepository;
import com.hostel.ordering.repository.OrderRepositoryCustom.SearchCriteria;
import com.hostel.ordering.repository.OtherEssentialRepository;
import com.hostel.ordering.ezee.EzeeChargePostService;
import com.hostel.ordering.ezee.EzeeChargePostService.SelectedGuestException;
import com.hostel.ordering.ezee.EzeeClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
// A scheduled method only runs once its bean exists; with lazy-initialization on, that would be
// the first order request after a restart. Create it eagerly.
@org.springframework.context.annotation.Lazy(false)
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private static final int MAX_ITEMS = 50;
    private static final int MAX_QUANTITY = 50;

    private final OrderRepository orderRepository;
    private final FCMNotificationService fcmNotificationService;
    private final AuditService auditService;
    private final OrderStatusService orderStatusService;
    private final MenuItemRepository menuItemRepository;
    private final OtherEssentialRepository otherEssentialRepository;
    private final EzeeChargePostService ezeeChargePostService;
    private final EzeeClient ezeeClient;
    private final IdempotencyService idempotencyService;
    private final DormitoryService dormitoryService;
    private final InventoryService inventoryService;
    private final KitchenHoursService kitchenHoursService;

    public OrderService(OrderRepository orderRepository,
                        FCMNotificationService fcmNotificationService,
                        AuditService auditService,
                        OrderStatusService orderStatusService,
                        MenuItemRepository menuItemRepository,
                        OtherEssentialRepository otherEssentialRepository,
                        EzeeChargePostService ezeeChargePostService,
                        EzeeClient ezeeClient,
                        IdempotencyService idempotencyService,
                        DormitoryService dormitoryService,
                        InventoryService inventoryService,
                        KitchenHoursService kitchenHoursService) {
        this.orderRepository = orderRepository;
        this.fcmNotificationService = fcmNotificationService;
        this.auditService = auditService;
        this.orderStatusService = orderStatusService;
        this.menuItemRepository = menuItemRepository;
        this.otherEssentialRepository = otherEssentialRepository;
        this.ezeeChargePostService = ezeeChargePostService;
        this.ezeeClient = ezeeClient;
        this.idempotencyService = idempotencyService;
        this.dormitoryService = dormitoryService;
        this.inventoryService = inventoryService;
        this.kitchenHoursService = kitchenHoursService;
    }

    public Order createOrder(CreateOrderRequest request, String createdBy) {
        return createOrder(request, createdBy, null);
    }

    public Order createOrder(CreateOrderRequest request, String createdBy, String idempotencyKey) {
        return createOrder(request, createdBy, idempotencyKey, false);
    }

    /**
     * Creates the order once per idempotencyKey. The key is stored on the order behind a unique
     * index, so a retry - after a lost response, a crash after the save, or a race between two
     * identical requests - gets the original order back instead of a second one. A crash before
     * the save leaves nothing behind, so a retry simply creates it.
     */
    public Order createOrder(CreateOrderRequest request, String createdBy, String idempotencyKey, boolean staff) {
        return createOrder(request, createdBy, idempotencyKey, staff, false);
    }

    public Order createOrder(CreateOrderRequest request, String createdBy, String idempotencyKey,
            boolean staff, boolean canPriceCustomItems) {
        boolean keyed = idempotencyKey != null && !idempotencyKey.isBlank();
        if (keyed) {
            Order existing = orderRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (existing != null) {
                syncInventorySales(existing.getId());
                return existing;
            }
        }

        // The dormitory list is admin-managed; a guest page that failed to load it must not be
        // able to book against a name that does not exist.
        boolean knownDormitory = dormitoryService.getAllDormitories().stream()
                .anyMatch(d -> d.getName() != null && d.getName().equals(request.getDormitory()));
        if (!knownDormitory) {
            throw new IllegalArgumentException("Unknown dormitory: " + request.getDormitory());
        }
        Order order = new Order();
        order.setBookingName(request.getBookingName());
        order.setDormitory(request.getDormitory());
        String kitchenInstructions = request.getKitchenInstructions();
        order.setKitchenInstructions(kitchenInstructions == null || kitchenInstructions.isBlank()
                ? null : kitchenInstructions.strip());
        order.setItems(request.getItems());
        order.setTotalAmount(request.getTotalAmount());
        if (keyed) {
            order.setIdempotencyKey(idempotencyKey);
        }

        repriceOrder(order, canPriceCustomItems);
        if (!staff && order.getItems().stream().anyMatch(item -> "MENU".equals(item.getType()))) {
            KitchenHoursService.Status hours = kitchenHoursService.getHours();
            if (!hours.openNow()) {
                throw new IllegalArgumentException("Kitchen is closed. Food can be ordered from " + hours.open() + ".");
            }
        }
        order.setCreatedAt(System.currentTimeMillis());
        order.setUpdatedAt(System.currentTimeMillis());
        String byUser = (createdBy != null && !createdBy.isEmpty()) ? createdBy : "Guest";
        order.setCreatedBy(byUser);
        order.setUpdatedBy(byUser);
        order.setAlreadyServed(request.isAlreadyServed() && canPriceCustomItems);
        order.setStatus(order.isAlreadyServed() ? "DELIVERED" : "ORDERED");

        Order saved;
        try {
            saved = orderRepository.save(order);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // Lost the race to an identical request: hand back the order it created.
            return orderRepository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
        }
        syncInventorySales(saved.getId());
        if (saved.isAlreadyServed()) {
            fcmNotificationService.sendOrderPostedNotification(saved);
        } else {
            fcmNotificationService.sendNewOrderNotification(saved);
        }
        log.info("New order created for {} in {}", saved.getBookingName(), saved.getDormitory());
        try {
            auditService.logAction("ORDER_CREATED", "Created order for " + saved.getBookingName() + " in " + saved.getDormitory());
        } catch (RuntimeException e) {
            // The order is saved. Failing the request here would invite a retry for work already done.
            log.warn("Could not audit creation of order {}: {}", saved.getId(), e.getMessage());
        }
        return saved;
    }

    private void syncInventorySales(String orderId) {
        try {
            inventoryService.syncSales(orderId);
        } catch (RuntimeException e) {
            log.warn("Could not sync inventory sales for order {}: {}", orderId, e.getClass().getSimpleName());
            try {
                auditService.logAction("INVENTORY_WRITE_FAILED", "Could not sync inventory sales for order " + orderId);
            } catch (RuntimeException auditFailure) {
                log.warn("Could not audit inventory failure for order {}: {}", orderId,
                        auditFailure.getClass().getSimpleName());
            }
        }
    }

    // Prices come from the database, never from the client — prevents total tampering.
    void repriceOrder(Order order) {
        repriceOrder(order, false);
    }

    void repriceOrder(Order order, boolean canPriceCustomItems) {
        if (order.getItems().size() > MAX_ITEMS) {
            throw new IllegalArgumentException("Too many items in order (max " + MAX_ITEMS + ")");
        }
        double total = 0;
        for (OrderItem item : order.getItems()) {
            if (item.getMenuItemId() == null || item.getMenuItemId().isBlank()) {
                throw new IllegalArgumentException("Item id is required");
            }
            if (item.getQuantity() == null || item.getQuantity() < 1 || item.getQuantity() > MAX_QUANTITY) {
                throw new IllegalArgumentException("Invalid quantity for item: " + item.getMenuItemName());
            }
            if (item.getMenuItemId().startsWith("custom:")) {
                if (!canPriceCustomItems) {
                    throw new IllegalArgumentException("Only Admin can add one-off items");
                }
                if (!item.getMenuItemId().matches("custom:[0-9a-fA-F-]{36}")) {
                    throw new IllegalArgumentException("Invalid one-off item ID");
                }
                if (!"CUSTOM_FOOD".equals(item.getType()) && !OrderItem.isCustomDrinks(item.getType())) {
                    throw new IllegalArgumentException("Choose food or drinks for the one-off item");
                }
                String name = item.getMenuItemName();
                if (name == null || name.isBlank() || name.strip().length() > 100
                        || name.chars().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("One-off item name must be 1–100 characters without line breaks");
                }
                Double customPrice = item.getPrice();
                if (customPrice == null || !Double.isFinite(customPrice) || customPrice <= 0
                        || customPrice > 100_000 || java.math.BigDecimal.valueOf(customPrice).scale() > 2) {
                    throw new IllegalArgumentException("One-off item price must be ₹0.01–₹100,000 with at most two decimals");
                }
                item.setMenuItemName(name.strip());
                item.setSubtotal(customPrice * item.getQuantity());
                total += item.getSubtotal();
                continue;
            }
            // The name is overwritten too: it is printed on the guest's eZee folio, so a
            // client-chosen name would let a cheap item be billed as something else.
            Double price = menuItemRepository.findById(item.getMenuItemId())
                    .filter(m -> !m.isDeleted())
                    .map(m -> { item.setType("MENU"); item.setMenuItemName(m.getName()); return m.getPrice(); })
                    .orElseGet(() -> otherEssentialRepository.findById(item.getMenuItemId())
                            .filter(e -> !e.isDeleted())
                            .map(e -> {
                                if (e.isAdminOnly() && !canPriceCustomItems) {
                                    throw new IllegalArgumentException("Only Admin can order " + e.getName());
                                }
                                item.setType("DRINKS");
                                item.setMenuItemName(e.getName());
                                return e.getPrice();
                            })
                            .orElse(null));
            if (price == null) {
                throw new IllegalArgumentException("Unknown item: " + item.getMenuItemId());
            }
            item.setPrice(price);
            item.setSubtotal(price * item.getQuantity());
            total += item.getSubtotal();
        }
        order.setTotalAmount(total);
    }

    public Order getOrder(String id) {
        return orderRepository.findById(id).orElse(null);
    }

    public List<Order> getFilteredOrders(String status, String dormitory, String search,
                                                Long dateFrom, Long dateTo, Long date, String sort) {
        SearchCriteria criteria = new SearchCriteria(status, dormitory, search, dateFrom, dateTo, date);
        List<Order> orders = orderRepository.searchOrders(criteria);

        if (sort != null) {
            Comparator<Order> comparator = switch (sort) {
                case "total_asc" -> Comparator.comparingDouble(Order::getTotalAmount);
                case "total_desc" -> Comparator.comparingDouble(Order::getTotalAmount).reversed();
                case "createdAt_asc" -> Comparator.comparingLong(Order::getCreatedAt);
                case "createdAt_desc" -> Comparator.comparingLong(Order::getCreatedAt).reversed();
                default -> null;
            };
            if (comparator != null) {
                orders = orders.stream().sorted(comparator).toList();
            }
        }

        return orders;
    }

    public Order updateOrderStatus(String id, String status, String updatedBy, Long expectedVersion) {
        Optional<Order> existing = orderRepository.findById(id);
        if (existing.filter(order -> "CHECKED".equalsIgnoreCase(order.getStatus())).isPresent()) {
            throw new IllegalArgumentException("This order was charged to the guest's eZee folio, so its status can't be changed here. "
                    + "Remove the charge in eZee first.");
        }
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("Status cannot be empty");
        }
        if ("CHECKED".equalsIgnoreCase(status.trim())) {
            throw new IllegalArgumentException("CHECKED is set only by posting a charge");
        }

        Set<String> validStatuses = orderStatusService.getAllStatuses().stream()
                .map(OrderStatusConfig::getValue)
                .collect(Collectors.toSet());

        if (!validStatuses.contains(status)) {
            throw new IllegalArgumentException("Invalid status: " + status + ". Valid statuses: " + validStatuses);
        }

        return existing
                .map(order -> {
                    if (expectedVersion != null && !expectedVersion.equals(order.getVersion())) {
                        throw new com.hostel.ordering.exception.StaleOrderException();
                    }
                    String oldStatus = order.getStatus();
                    order.setStatus(status);
                    order.setUpdatedAt(System.currentTimeMillis());
                    if (updatedBy != null) {
                        order.setUpdatedBy(updatedBy);
                    }
                    Order updated = orderRepository.save(order);
                    syncInventorySales(updated.getId());
                    log.info("Order for {} status updated: {} -> {}", order.getBookingName(), oldStatus, status);
                    auditService.logAction("ORDER_STATUS_UPDATED", "Status updated for " + order.getBookingName() + ": " + oldStatus + " -> " + status);

                    if ("CANCELLED".equalsIgnoreCase(status)) {
                        if (!updated.isAlreadyServed()) {
                            fcmNotificationService.sendOrderCancelledNotification(updated);
                        }
                        if ("QUEUED".equals(updated.getChargePostStatus())) {
                            Order voided = ezeeChargePostService.voidPost(updated);
                            updated = orderRepository.save(voided);
                            syncInventorySales(updated.getId());
                            if (!"VOIDED".equals(voided.getChargePostStatus())) {
                                auditService.logAction("ORDER_CHARGEPOST_VOID_FAILED",
                                        "Failed to void eZee charge for " + updated.getBookingName() + ": " + voided.getChargePostError());
                            }
                        }
                    }

                    return updated;
                })
                .orElse(null);
    }

    // A charge that reached eZee cannot be voided, and the order is the only local record of it.
    private static boolean hasPostedCharge(Order o) {
        return "QUEUED".equals(o.getChargePostStatus())
                || "IN_PROGRESS".equals(o.getChargePostStatus())
                || (o.getChargePostedItems() != null && !o.getChargePostedItems().isEmpty());
    }

    // Bulk clears are for history; they leave the live queue and charged orders alone.
    private static boolean isProtectedFromBulkDelete(Order o) {
        return hasPostedCharge(o) || "ORDERED".equals(o.getStatus());
    }

    public void deleteOrder(String id) {
        orderRepository.findById(id).ifPresent(order -> {
            if (hasPostedCharge(order)) {
                throw new IllegalArgumentException(
                        "This order has a charge posted to eZee and cannot be deleted.");
            }
            orderRepository.delete(order);
            log.info("Order for {} deleted successfully", order.getBookingName());
            auditService.logAction("ORDER_DELETED", "Deleted order for " + order.getBookingName());
        });
    }

    /** Returns how many orders were deleted; pending and charged orders are skipped. */
    public int deleteAllOrders() {
        List<Order> deletable = orderRepository.findAll().stream()
                .filter(o -> !isProtectedFromBulkDelete(o))
                .toList();
        orderRepository.deleteAll(deletable);
        log.warn("{} orders cleared from the system", deletable.size());
        auditService.logAction("ORDERS_BULK_DELETED", "Cleared " + deletable.size() + " orders");
        return deletable.size();
    }

    /** Returns how many orders were deleted; pending and charged orders are skipped. */
    public int deleteFilteredOrders(String status, String dormitory, String search, Long dateFrom, Long dateTo, Long date) {
        List<Order> deletable = getFilteredOrders(status, dormitory, search, dateFrom, dateTo, date, null).stream()
                .filter(o -> !isProtectedFromBulkDelete(o))
                .toList();
        orderRepository.deleteAll(deletable);
        auditService.logAction("ORDERS_FILTERED_DELETED", "Deleted " + deletable.size() + " filtered orders");
        return deletable.size();
    }

    public Order postChargeForOrder(String orderId, String room, String folio, String reservation,
            String updatedBy, boolean acknowledgeUnconfirmed) {
        if (folio == null) {
            throw new IllegalArgumentException("This version of the staff app can't post charges safely. "
                    + "Update the Mosaic staff app to 1.10.5 or newer, or use the web admin.");
        }
        if (folio.isBlank()) {
            throw new IllegalArgumentException("This guest has no folio in eZee, so the charge can't be posted. "
                    + "Check the booking in eZee.");
        }
        // The claim and progress saves must commit independently of the eZee calls.
        Order order = orderRepository.claimForChargePost(orderId, room, acknowledgeUnconfirmed);
        if (order == null) {
            Order conflict = orderRepository.findById(orderId).orElse(null);
            if (conflict == null) {
                return null;
            }
            String state = conflict.getChargePostStatus();
            if ("IN_PROGRESS".equals(state)) {
                log.warn("Chargepost already in progress for order {}", orderId);
                conflict.setChargePostError("Chargepost is already being posted by another request");
                return conflict;
            }
            if ("QUEUED".equals(state)) {
                log.warn("Chargepost already queued for order {}, ignoring duplicate post request", orderId);
                return conflict;
            }
            if ("FAILED".equals(state)) {
                boolean unconfirmed = conflict.getChargePostedItems() != null && conflict.getChargePostedItems().stream()
                        .anyMatch(i -> i.startsWith(EzeeChargePostService.UNCONFIRMED_PREFIX));
                if (unconfirmed && !acknowledgeUnconfirmed) {
                    throw new com.hostel.ordering.exception.ChargeUnconfirmedException(
                            "eZee did not confirm an earlier attempt, so an item may already be on the guest's folio. "
                                    + "Check the folio in eZee first; if the item is not there, post again and confirm.");
                }
                throw new IllegalArgumentException("Part of this charge is already on room "
                        + conflict.getChargePostRoom() + ". Retry in that room.");
            }
            throw new IllegalArgumentException(
                    "Only DELIVERED orders can be posted to eZee (this one is " + conflict.getStatus() + ").");
        }

        if (updatedBy != null) {
            order.setUpdatedBy(updatedBy);
        }

        Order result;
        SelectedGuestException selectionError = null;
        try {
            result = ezeeChargePostService.post(order, room, folio, reservation, this::saveChargePostProgress);
        } catch (SelectedGuestException e) {
            selectionError = e;
            result = order;
        } catch (OptimisticLockingFailureException e) {
            log.warn("Chargepost lost its claim for order {}", orderId);
            return orderRepository.findById(orderId).orElse(null);
        } catch (DataAccessException e) {
            // Leave the last persisted progress for recovery when a checkpoint write fails.
            throw e;
        } catch (Exception e) {
            log.error("Chargepost threw exception for order {}", orderId, e);
            // Whatever was already posted stays recorded: eZee cannot void it, so a retry has to
            // know which items it must skip. FAILED (not null) keeps the retry pinned to that room.
            order.setChargePostStatus("FAILED");
            order.setChargePostError("Chargepost exception - check the guest's folio in eZee before retrying: "
                    + e.getMessage());
            result = order;
        }

        // Combine status changes before save for atomicity
        boolean checked = "QUEUED".equals(result.getChargePostStatus());
        if (checked) {
            result.setStatus("CHECKED");
            result.setUpdatedAt(System.currentTimeMillis());
        }

        Order saved;
        try {
            saved = orderRepository.save(result);
            syncInventorySales(saved.getId());
        } catch (OptimisticLockingFailureException e) {
            log.warn("Chargepost save failed for order {} due to concurrent update", orderId);
            // Reload and return the current state rather than failing the request
            saved = orderRepository.findById(orderId).orElse(result);
        }

        if ("QUEUED".equals(saved.getChargePostStatus())) {
            log.info("Order for {} posted to eZee and marked CHECKED", saved.getBookingName());
            // bookingName is typed by the guest on the public order page and is not verified,
            // so the audit trail has to record both what the guest claimed and which folio the
            // charge actually reached. Without the folio and the dormitory a mis-post cannot be
            // reconstructed after the fact.
            auditService.logAction("ORDER_CHECKED",
                    "Order for \"" + saved.getBookingName() + "\" (dormitory: "
                            + (saved.getDormitory() != null ? saved.getDormitory() : "-")
                            + ") posted to eZee room " + room
                            + " folio " + (saved.getChargePostFolio() != null ? saved.getChargePostFolio() : "-")
                            + " and marked CHECKED");
        } else {
            log.warn("Chargepost failed for order {}, status: {}", saved.getId(), saved.getChargePostError());
            auditService.logAction("ORDER_CHARGEPOST_FAILED", "Chargepost failed for " + saved.getBookingName() + ": " + saved.getChargePostError());
        }

        if (selectionError != null) {
            throw selectionError;
        }
        return saved;
    }

    private void saveChargePostProgress(Order order) {
        try {
            // Spring Data checks and advances Order.version on each save.
            orderRepository.save(order);
        } catch (DataAccessException e) {
            throw e;
        } catch (RuntimeException e) {
            // A failed save may have advanced the in-memory version. Do not save it again.
            throw new DataAccessResourceFailureException("Could not checkpoint charge posting", e);
        }
    }

    // Longer than any post can run: EzeeChargePostService stops sending after 5 minutes, and its
    // last in-flight calls are bounded by their own timeouts.
    private static final long STALE_CLAIM_MS = 15 * 60 * 1000;

    /**
     * A claim held for fifteen minutes belongs to a process that died mid-post (a post is at most a few
     * minutes of eZee calls). Items may or may not have reached eZee, so the order becomes an
     * unconfirmed FAILED one: an admin checks the folio, acknowledges, and can retry. Before this
     * it stayed IN_PROGRESS forever.
     */
    @org.springframework.scheduling.annotation.Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void recoverStaleChargePosts() {
        for (Order order : orderRepository.findStaleChargePosts(System.currentTimeMillis() - STALE_CLAIM_MS)) {
            List<String> items = order.getChargePostedItems() != null
                    ? new ArrayList<>(order.getChargePostedItems()) : new ArrayList<>();
            if (items.stream().noneMatch(i -> i.startsWith(EzeeChargePostService.UNCONFIRMED_PREFIX))) {
                items.add(EzeeChargePostService.UNCONFIRMED_PREFIX + "interrupted");
            }
            order.setChargePostedItems(items);
            order.setChargePostStatus("FAILED");
            order.setChargePostError("The posting was interrupted before it finished. Check the guest's folio in eZee"
                    + " before posting again.");
            try {
                orderRepository.save(order);
            } catch (OptimisticLockingFailureException e) {
                log.warn("Chargepost progress changed during recovery for order {}", order.getId());
                continue;
            }
            syncInventorySales(order.getId());
            auditService.logAction("ORDER_CHARGEPOST_INTERRUPTED", "Charge post for order " + order.getId()
                    + " was interrupted; marked FAILED pending a folio check");
        }
    }

    public List<Map<String, String>> searchEzeeCandidates(String name) {
        try {
            LinkedHashMap<String, String> fields = new LinkedHashMap<>();
            fields.put("auth", ezeeClient.getAuthCode());
            fields.put("oprn", "roomlist");
            List<Map<String, String>> rows = ezeeClient.postForRoomRows(fields);
            log.info("eZee roomlist returned {} rows for search name={}", rows.size(), name);

            if (name == null || name.isBlank()) {
                return rows;
            }
            String needle = name.toLowerCase();
            return rows.stream()
                    .filter(row -> row.get("guestname") != null && row.get("guestname").toLowerCase().contains(needle))
                    .toList();
        } catch (IllegalStateException e) {
            // An outage must not look like "no such guest" - the admin would stop searching.
            log.warn("eZee search failed for name={}: {}", name, e.getMessage());
            throw new com.hostel.ordering.ezee.EzeeUnavailableException("eZee search failed", e);
        }
    }

    public Object getIdempotencyResult(String idempotencyKey) {
        return idempotencyService.getIfPresent(idempotencyKey);
    }

    public <T> T getIdempotencyResult(String idempotencyKey, Class<T> type) {
        return idempotencyService.getIfPresent(idempotencyKey, type);
    }

    public void cacheIdempotencyResult(String idempotencyKey, Object result) {
        idempotencyService.put(idempotencyKey, result);
    }

}
