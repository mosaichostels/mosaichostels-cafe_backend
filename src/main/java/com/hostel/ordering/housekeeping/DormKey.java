package com.hostel.ordering.housekeeping;

import java.util.Locale;
import java.util.regex.Pattern;

public final class DormKey {
    private static final Pattern BED_NAME = Pattern.compile("^(.+)-(\\d+)$");

    private DormKey() {}

    public record Dorm(String key, String name) {}

    public static Dorm of(String roomName) {
        if (roomName == null || roomName.isBlank()) {
            throw new IllegalArgumentException("Room name is required");
        }
        String name = roomName.strip();
        var bed = BED_NAME.matcher(name);
        String dorm = bed.matches() ? bed.group(1) : name;
        return new Dorm(dorm.toUpperCase(Locale.ROOT), "Room " + dorm);
    }
}
