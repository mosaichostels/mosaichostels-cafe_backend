package com.hostel.ordering.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record InventoryEntryRequest(
        @NotBlank String itemId,
        @NotBlank String kind,
        @NotNull Integer quantity,
        @Size(max = 200) String note) {
}
