package com.hostel.ordering.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public class OrderItem {
    @NotBlank(message = "Menu item ID cannot be blank")
    private String menuItemId;

    @NotBlank(message = "Menu item name cannot be blank")
    private String menuItemName;

    @Min(value = 1, message = "Quantity must be at least 1")
    @Max(value = 50, message = "Quantity must not exceed 50")
    private Integer quantity;

    @NotNull(message = "Price cannot be null")
    @Min(value = 0, message = "Price cannot be negative")
    private Double price;

    private Double subtotal;

    @NotBlank(message = "Type cannot be blank")
    private String type;

    // Frozen at order time like name/price, from OtherEssential.category. Only set for
    // drinks items; used to route Beverages (pre-packaged, no prep) away from Kitchen.
    private String category;

    public OrderItem() {}

    public String getMenuItemId() { return menuItemId; }
    public void setMenuItemId(String menuItemId) { this.menuItemId = menuItemId; }

    public String getMenuItemName() { return menuItemName; }
    public void setMenuItemName(String menuItemName) { this.menuItemName = menuItemName; }

    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }

    public Double getPrice() { return price; }
    public void setPrice(Double price) { this.price = price; }

    public Double getSubtotal() { return subtotal; }
    public void setSubtotal(Double subtotal) { this.subtotal = subtotal; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    /** DRINKS replaced ESSENTIAL on 2026-12-29; orders placed before then still have the old value. */
    public static boolean isDrinks(String type) {
        return "DRINKS".equals(type) || "ESSENTIAL".equals(type);
    }

    public static boolean isCustomDrinks(String type) {
        return "CUSTOM_DRINKS".equals(type) || "CUSTOM_ESSENTIAL".equals(type);
    }
}