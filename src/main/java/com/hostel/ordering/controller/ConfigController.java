package com.hostel.ordering.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.hostel.ordering.model.Category;
import com.hostel.ordering.model.Dormitory;
import com.hostel.ordering.model.OrderStatusConfig;
import com.hostel.ordering.service.CategoryService;
import com.hostel.ordering.service.DormitoryService;
import com.hostel.ordering.service.KitchenHoursService;
import com.hostel.ordering.service.OrderStatusService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/config")
public class ConfigController {

    private final CategoryService categoryService;
    private final DormitoryService dormitoryService;
    private final OrderStatusService orderStatusService;
    private final KitchenHoursService kitchenHoursService;

    public ConfigController(CategoryService categoryService,
                            DormitoryService dormitoryService,
                            OrderStatusService orderStatusService,
                            KitchenHoursService kitchenHoursService) {
        this.categoryService = categoryService;
        this.dormitoryService = dormitoryService;
        this.orderStatusService = orderStatusService;
        this.kitchenHoursService = kitchenHoursService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getConfig() {
        Map<String, Object> config = new HashMap<>();

        List<String> dormNames = dormitoryService.getAllDormitories().stream()
                .map(Dormitory::getName)
                .collect(Collectors.toList());
        config.put("dormitories", dormNames);

        config.put("orderStatuses", orderStatusService.getAllStatuses());

        List<Category> menuCategories = categoryService.getMenuCategories();
        List<Category> essentialCategories = categoryService.getEssentialCategories();
        config.put("categories", menuCategories);
        config.put("essentialCategories", essentialCategories);
        config.put("kitchenHours", kitchenHoursService.getHours());

        return ResponseEntity.ok(config);
    }

    @PutMapping("/kitchen-hours")
    @PreAuthorize("hasRole('ADMIN')")
    public KitchenHoursService.Status updateKitchenHours(@RequestBody JsonNode body) {
        JsonNode enabled = body.path("enabled");
        if (!enabled.isBoolean()) {
            throw new IllegalArgumentException("Enabled must be a boolean.");
        }
        return kitchenHoursService.update(enabled.booleanValue(),
                optionalKitchenTime(body.path("open")), optionalKitchenTime(body.path("close")));
    }

    private String optionalKitchenTime(JsonNode time) {
        if (time.isMissingNode() || time.isNull()) {
            return null;
        }
        if (!time.isTextual()) {
            throw new IllegalArgumentException("Opening and closing times must use HH:mm format.");
        }
        return time.textValue();
    }

    @PostMapping("/categories")
    @PreAuthorize("hasRole('ADMIN')")
    public Category addCategory(@RequestBody Category category) {
        return categoryService.createCategory(category);
    }

    @PutMapping("/categories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Category updateCategory(@PathVariable String id, @RequestBody Category category) {
        return categoryService.updateCategory(id, category);
    }

    @DeleteMapping("/categories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteCategory(@PathVariable String id) {
        categoryService.deleteCategory(id);
    }

    @PostMapping("/dormitories")
    @PreAuthorize("hasRole('ADMIN')")
    public Dormitory addDormitory(@RequestBody Dormitory dormitory) {
        return dormitoryService.addDormitory(dormitory);
    }

    @PutMapping("/dormitories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Dormitory updateDormitory(@PathVariable String id, @RequestBody Dormitory dormitory) {
        return dormitoryService.updateDormitory(id, dormitory);
    }

    @DeleteMapping("/dormitories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteDormitory(@PathVariable String id) {
        dormitoryService.deleteDormitory(id);
    }

    @GetMapping("/dormitories")
    public List<Dormitory> getFullDormitories() {
        return dormitoryService.getAllDormitories();
    }

    @PostMapping("/statuses")
    @PreAuthorize("hasRole('ADMIN')")
    public OrderStatusConfig addStatus(@RequestBody OrderStatusConfig status) {
        return orderStatusService.addStatus(status);
    }

    @DeleteMapping("/statuses/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteStatus(@PathVariable String id) {
        orderStatusService.deleteStatus(id);
    }
}
