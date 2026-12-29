package com.hostel.ordering.service;

import com.hostel.ordering.model.OtherEssential;
import com.hostel.ordering.repository.OtherEssentialRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class OtherEssentialService {
    private static final Logger log = LoggerFactory.getLogger(OtherEssentialService.class);

    private final OtherEssentialRepository otherEssentialRepository;
    private final AuditService auditService;

    public OtherEssentialService(OtherEssentialRepository otherEssentialRepository, AuditService auditService) {
        this.otherEssentialRepository = otherEssentialRepository;
        this.auditService = auditService;
    }

    public OtherEssential createOtherEssential(OtherEssential otherEssential) {
        validate(otherEssential);
        OtherEssential saved = otherEssentialRepository.save(otherEssential);
        log.info("New essential item created: {}", saved.getName());
        auditService.logAction("ESSENTIAL_CREATED", "Created essential item: " + saved.getName() + " with price " + saved.getPrice());
        return saved;
    }

    public OtherEssential getOtherEssential(String id) {
        return otherEssentialRepository.findById(id).orElse(null);
    }

    public List<OtherEssential> getAllOtherEssentials() {
        // Soft-deleted rows must not leak: this endpoint is permitAll, and the admin list calls
        // it, so a deleted item would both stay publicly readable and reappear in the panel that
        // deleted it. search() already filters them via 'deleted': { $ne: true }.
        return otherEssentialRepository.findAll().stream()
                .filter(item -> !item.isDeleted())
                .collect(java.util.stream.Collectors.toList());
    }

    public List<OtherEssential> getAvailableOtherEssentials(String category, String sort) {
        List<OtherEssential> items = ((category != null && !category.isBlank())
                ? otherEssentialRepository.findByAvailableTrueAndCategoryOrderByNameAsc(category)
                : otherEssentialRepository.findByAvailableTrueOrderByNameAsc())
                .stream().filter(item -> !item.isAdminOnly()).collect(java.util.stream.Collectors.toList());

        String finalSort = (sort == null || sort.isBlank()) ? "price_asc" : sort;

        java.util.Comparator<OtherEssential> comparator = switch (finalSort) {
            case "price_asc" -> java.util.Comparator.comparingDouble(OtherEssential::getPrice);
            case "price_desc" -> java.util.Comparator.comparingDouble(OtherEssential::getPrice).reversed();
            case "name_asc" -> java.util.Comparator.comparing(OtherEssential::getName);
            default -> null;
        };

        if (comparator != null) {
            return items.stream().sorted(comparator).toList();
        }

        return items;
    }

    public List<OtherEssential> searchOtherEssentials(String query, boolean availableOnly) {
        // The repository interpolates this straight into a $regex, and the search endpoint is
        // unauthenticated, so an unescaped query is a regex anyone on the internet can run -
        // including a catastrophically backtracking one. Pattern.quote makes it a literal,
        // matching what OrderRepositoryImpl already does for the order search.
        String literal = java.util.regex.Pattern.quote(query == null ? "" : query);
        if (availableOnly) {
            return otherEssentialRepository.findByNameContainingIgnoreCaseAndAvailableTrueOrderByNameAsc(literal);
        }
        return otherEssentialRepository.findByNameContainingIgnoreCaseOrderByNameAsc(literal);
    }

    public OtherEssential updateOtherEssential(String id, OtherEssential otherEssential) {
        return otherEssentialRepository.findById(id)
                .map(existing -> {
                    String oldName = existing.getName();
                    if (otherEssential.getName() != null) existing.setName(otherEssential.getName());
                    if (otherEssential.getDescription() != null) existing.setDescription(otherEssential.getDescription());
                    if (otherEssential.getPrice() != null) existing.setPrice(otherEssential.getPrice());
                    if (otherEssential.getCategory() != null) existing.setCategory(otherEssential.getCategory());
                    if (otherEssential.getAvailable() != null) existing.setAvailable(otherEssential.getAvailable());
                    if (otherEssential.getAdminOnly() != null) existing.setAdminOnly(otherEssential.getAdminOnly());
                    validate(existing);
                    // Updating a removed item is how the panel's Undo restores it.
                    existing.setDeleted(false);
                    OtherEssential updated = otherEssentialRepository.save(existing);
                    log.info("Essential item updated: {} -> {}", oldName, updated.getName());
                    auditService.logAction("ESSENTIAL_UPDATED", "Updated essential item: " + oldName + " -> " + updated.getName());
                    return updated;
                })
                .orElse(null);
    }

    private static void validate(OtherEssential item) {
        if (item.getName() == null || item.getName().isBlank() || item.getName().length() > 100) {
            throw new IllegalArgumentException("Name must be between 1 and 100 characters");
        }
        if (item.getCategory() == null || item.getCategory().isBlank() || item.getCategory().length() > 100) {
            throw new IllegalArgumentException("Category must be between 1 and 100 characters");
        }
        if (item.getDescription() != null && item.getDescription().length() > 500) {
            throw new IllegalArgumentException("Description must be at most 500 characters");
        }
        if (item.getPrice() == null || !Double.isFinite(item.getPrice()) || item.getPrice() <= 0) {
            throw new IllegalArgumentException("Price must be a finite positive number");
        }
        if (item.getAvailable() == null) {
            throw new IllegalArgumentException("Availability is required");
        }
    }

    public void deleteOtherEssential(String id) {
        otherEssentialRepository.findById(id).ifPresent(item -> {
            item.setDeleted(true);
            otherEssentialRepository.save(item);
            log.info("Essential item {} marked as deleted", item.getName());
            auditService.logAction("ESSENTIAL_DELETED", "Deleted essential item: " + item.getName());
        });
    }
}
