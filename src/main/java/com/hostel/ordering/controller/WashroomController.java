package com.hostel.ordering.controller;

import com.hostel.ordering.housekeeping.WashroomItem;
import com.hostel.ordering.housekeeping.WashroomItemRepository;
import com.hostel.ordering.housekeeping.WashroomPhotoStore;
import com.hostel.ordering.housekeeping.WashroomPhotoStore.PhotoTooLargeException;
import com.hostel.ordering.housekeeping.WashroomSelfCheckException;
import com.hostel.ordering.housekeeping.WashroomService;
import com.hostel.ordering.housekeeping.WashroomStateException;
import com.hostel.ordering.housekeeping.WashroomStatus;
import com.hostel.ordering.model.ErrorResponse;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.CleaningNotifier;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/washrooms")
public class WashroomController {

    private static final Logger log = LoggerFactory.getLogger(WashroomController.class);

    private final WashroomService service;
    private final WashroomItemRepository items;
    private final WashroomPhotoStore photos;
    private final CleaningNotifier notifier;
    private final AuditService auditService;

    public WashroomController(WashroomService service, WashroomItemRepository items, WashroomPhotoStore photos,
            CleaningNotifier notifier, AuditService auditService) {
        this.service = service;
        this.items = items;
        this.photos = photos;
        this.notifier = notifier;
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','HOUSEKEEPING')")
    public Map<String, List<ItemResponse>> list() {
        return Map.of("open", service.listOpen().stream().map(ItemResponse::from).toList(),
                "awaitingCheck", service.listAwaitingCheck().stream().map(ItemResponse::from).toList());
    }

    @PostMapping("/{id}/done")
    @PreAuthorize("hasRole('HOUSEKEEPING')")
    public ItemResponse done(@PathVariable String id, @RequestPart(value = "photo", required = false) MultipartFile photo,
            Authentication authentication) throws IOException {
        if (photo == null) {
            throw new IllegalArgumentException("A washroom photo is required");
        }
        WashroomItem item = service.markDone(id, photo.getBytes(), authentication.getName());
        notifier.washroomDone(item.getId(), item.getDormName(), item.getDoneBy());
        return ItemResponse.from(item);
    }

    @GetMapping("/{id}/photo")
    @PreAuthorize("hasAnyRole('ADMIN','HOUSEKEEPING')")
    public ResponseEntity<byte[]> photo(@PathVariable String id) {
        WashroomItem item = items.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Washroom item not found"));
        if (item.getPhotoId() == null) {
            throw new NoSuchElementException("Washroom photo not found");
        }
        var photo = photos.load(item.getPhotoId())
                .orElseThrow(() -> new NoSuchElementException("Washroom photo not found"));
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.parseMediaType(photo.contentType()))
                .body(photo.bytes());
    }

    @PostMapping("/{id}/verify")
    @PreAuthorize("hasRole('ADMIN')")
    public ItemResponse verify(@PathVariable String id, Authentication authentication) {
        WashroomItem item = service.verify(id, authentication.getName());
        audit("WASHROOM_VERIFIED", "Verified washroom item " + id);
        return ItemResponse.from(item);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasRole('ADMIN')")
    public ItemResponse reject(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
            Authentication authentication) {
        String reason = body != null && body.get("reason") instanceof String value ? value : null;
        WashroomItem item = service.reject(id, reason, authentication.getName());
        audit("WASHROOM_REJECTED", "Rejected washroom item " + id + ": " + item.getRejectReason());
        notifier.washroomRejected(item.getId(), item.getDormName(), item.getRejectReason());
        return ItemResponse.from(item);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> remove(@PathVariable String id) {
        service.remove(id);
        audit("WASHROOM_REMOVED", "Removed washroom item " + id);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(WashroomSelfCheckException.class)
    public ResponseEntity<Map<String, String>> selfCheckForbidden(WashroomSelfCheckException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(WashroomStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(WashroomStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", ex.getMessage(), "item", ItemResponse.from(ex.getCurrent())));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ErrorResponse> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(new ErrorResponse(ex.getMessage()));
    }

    @ExceptionHandler(PhotoTooLargeException.class)
    public ResponseEntity<ErrorResponse> photoTooLarge(PhotoTooLargeException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(new ErrorResponse(ex.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> badRequestBody() {
        return ResponseEntity.badRequest().body(new ErrorResponse("Expected a JSON object with a rejection reason"));
    }

    private void audit(String action, String details) {
        try {
            auditService.logAction(action, details);
        } catch (RuntimeException ex) {
            log.warn("Audit {} failed: {}", action, ex.toString());
        }
    }

    public record ItemResponse(String id, String dormName, WashroomStatus status, String doneBy, Long doneAt,
            String rejectReason, String rejectedBy, String verifiedBy, Long verifiedAt, boolean hasPhoto) {

        private static ItemResponse from(WashroomItem item) {
            return new ItemResponse(item.getId(), item.getDormName(), item.getStatus(), item.getDoneBy(),
                    item.getDoneAt(), item.getRejectReason(), item.getRejectedBy(), item.getVerifiedBy(),
                    item.getVerifiedAt(), item.getPhotoId() != null);
        }
    }
}
