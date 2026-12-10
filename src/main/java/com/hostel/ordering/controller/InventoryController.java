package com.hostel.ordering.controller;

import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.service.InventoryService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/inventory")
public class InventoryController {
    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<InventoryRow> summary() {
        return inventoryService.summary();
    }

    @PostMapping("/entries")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<InventoryEntry> record(@Valid @RequestBody InventoryEntryRequest request,
                                                 Authentication authentication) {
        InventoryEntry entry = inventoryService.record(request, authentication.getName());
        return ResponseEntity.status(HttpStatus.CREATED).body(entry);
    }

    @GetMapping("/{itemId}/history")
    @PreAuthorize("hasRole('ADMIN')")
    public InventoryHistory history(@PathVariable String itemId) {
        return inventoryService.history(itemId);
    }
}
