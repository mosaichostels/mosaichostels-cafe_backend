package com.hostel.ordering.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.ArrayList;
import java.util.List;

@Document(collection = "orders")
// Every list view queries by status and shows newest first; without this the lookup is a
// collection scan that degrades as orders accumulate.
@CompoundIndex(name = "status_createdAt", def = "{'status': 1, 'createdAt': -1}")
public class Order {
    @Id
    private String id;

    @NotBlank(message = "Booking name is required")
    private String bookingName;

    @NotBlank(message = "Dormitory is required")
    private String dormitory;

    private String kitchenInstructions;

    @NotEmpty(message = "Items list cannot be empty")
    private List<OrderItem> items;

    private Double totalAmount;
    private String status;
    private boolean alreadyServed;
    public boolean isAlreadyServed() { return alreadyServed; }
    public void setAlreadyServed(boolean alreadyServed) { this.alreadyServed = alreadyServed; }
    private String createdBy;
    private String updatedBy;
    private Long createdAt;
    private Long updatedAt;
    @Version
    private Long version;

    // The client's Idempotency-Key for the request that created this order. The unique index is
    // what makes "create once" atomic: of two requests with one key, the database rejects the
    // second save. Sparse, so orders without a key (and all older orders) are not constrained.
    @Indexed(unique = true, sparse = true)
    @JsonIgnore
    private String idempotencyKey;

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }

    public Order() {}

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getBookingName() { return bookingName; }
    public void setBookingName(String bookingName) { this.bookingName = bookingName; }

    public String getDormitory() { return dormitory; }
    public void setDormitory(String dormitory) { this.dormitory = dormitory; }

    public String getKitchenInstructions() { return kitchenInstructions; }
    public void setKitchenInstructions(String kitchenInstructions) { this.kitchenInstructions = kitchenInstructions; }

    public List<OrderItem> getItems() { return items; }
    public void setItems(List<OrderItem> items) { this.items = items; }

    public Double getTotalAmount() { return totalAmount; }
    public void setTotalAmount(Double totalAmount) { this.totalAmount = totalAmount; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }

    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }

    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    // eZee chargepost state: null = never posted, IN_PROGRESS = claimed,
    // QUEUED = eZee accepted it, FAILED = see chargePostError. Removal is manual in eZee.
    private String chargePostStatus;
    private String chargePostRequestId;
    private String chargePostError;
    private String chargePostRoom;
    private String chargePostFolio;
    // The eZee reservation the folio belongs to; a retry must resolve to the same one.
    private String chargePostReservation;
    private Long chargePostAt;

    // Cart line IDs confirmed by eZee, plus UNCONFIRMED entries for lines that may have posted.
    // A retry skips confirmed lines and requires acknowledgement for unconfirmed outcomes.
    private List<String> chargePostedItems = new ArrayList<>();

    public String getChargePostStatus() { return chargePostStatus; }
    public void setChargePostStatus(String chargePostStatus) { this.chargePostStatus = chargePostStatus; }

    public String getChargePostRequestId() { return chargePostRequestId; }
    public void setChargePostRequestId(String chargePostRequestId) { this.chargePostRequestId = chargePostRequestId; }

    public String getChargePostError() { return chargePostError; }
    public void setChargePostError(String chargePostError) { this.chargePostError = chargePostError; }

    public String getChargePostRoom() { return chargePostRoom; }
    public void setChargePostRoom(String chargePostRoom) { this.chargePostRoom = chargePostRoom; }

    public String getChargePostReservation() { return chargePostReservation; }
    public void setChargePostReservation(String chargePostReservation) { this.chargePostReservation = chargePostReservation; }

    public String getChargePostFolio() { return chargePostFolio; }
    public void setChargePostFolio(String chargePostFolio) { this.chargePostFolio = chargePostFolio; }

    public Long getChargePostAt() { return chargePostAt; }
    public void setChargePostAt(Long chargePostAt) { this.chargePostAt = chargePostAt; }

    public List<String> getChargePostedItems() { return chargePostedItems; }
    public void setChargePostedItems(List<String> chargePostedItems) { this.chargePostedItems = chargePostedItems; }
}
