package com.hostel.ordering.housekeeping;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Lazy(false)
public class WashroomPhotoCleanupTask {
    private static final Logger logger = LoggerFactory.getLogger(WashroomPhotoCleanupTask.class);
    private final WashroomPhotoStore photos;

    public WashroomPhotoCleanupTask(WashroomPhotoStore photos) {
        this.photos = photos;
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Kolkata")
    public void cleanup() {
        int deleted = photos.deleteOlderThan(Instant.now().minus(14, ChronoUnit.DAYS));
        logger.info("Deleted {} expired washroom photos", deleted);
    }
}
