package com.hostel.ordering.service;

import com.hostel.ordering.model.KitchenHours;
import com.hostel.ordering.pms.PmsDates;
import com.hostel.ordering.repository.KitchenHoursRepository;
import java.time.Clock;
import java.time.LocalTime;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class KitchenHoursService {

    private static final String ID = "kitchen-hours";
    private static final KitchenHours DEFAULT_HOURS = new KitchenHours(ID, false, null, null);
    private static final Pattern TIME = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private final KitchenHoursRepository repository;
    private final AuditService auditService;
    private final Clock clock;

    public KitchenHoursService(KitchenHoursRepository repository, AuditService auditService, Clock clock) {
        this.repository = repository;
        this.auditService = auditService;
        this.clock = clock;
    }

    public record Status(boolean enabled, String open, String close, boolean openNow) {}

    public Status getHours() {
        return status(readHours());
    }

    public synchronized Status update(boolean enabled, String open, String close) {
        if (enabled && (open == null || close == null)) {
            throw new IllegalArgumentException("Opening and closing times are required when kitchen hours are enabled.");
        }
        if (!enabled && (open == null || close == null)) {
            KitchenHours previous = readHours();
            open = open == null ? previous.open() : open;
            close = close == null ? previous.close() : close;
        }
        if ((open != null && !TIME.matcher(open).matches()) || (close != null && !TIME.matcher(close).matches())) {
            throw new IllegalArgumentException("Opening and closing times must use HH:mm format.");
        }
        if (open != null && open.equals(close)) {
            throw new IllegalArgumentException("Opening and closing times must be different.");
        }

        KitchenHours saved = repository.save(new KitchenHours(ID, enabled, open, close));
        auditService.logAction("KITCHEN_HOURS_UPDATED",
                "Updated kitchen hours (enabled=" + saved.enabled() + ", open=" + saved.open()
                        + ", close=" + saved.close() + ")");
        return status(saved);
    }

    private KitchenHours readHours() {
        return repository.findById(ID).orElse(DEFAULT_HOURS);
    }

    private Status status(KitchenHours hours) {
        return new Status(hours.enabled(), hours.open(), hours.close(), !hours.enabled() || isOpen(hours));
    }

    private boolean isOpen(KitchenHours hours) {
        LocalTime open = LocalTime.parse(hours.open());
        LocalTime close = LocalTime.parse(hours.close());
        LocalTime now = LocalTime.now(clock.withZone(PmsDates.IST));
        if (close.isBefore(open)) {
            return !now.isBefore(open) || now.isBefore(close);
        }
        return !now.isBefore(open) && now.isBefore(close);
    }
}
