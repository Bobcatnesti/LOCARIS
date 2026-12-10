package com.locaris.models;

/** Queue urgency. Lower rank wins first, then the oldest request. */
public enum RequestPriority {
    EMERGENCY,
    URGENT,
    ROUTINE;

    public static RequestPriority parse(String value) {
        if (value == null || value.isBlank()) return ROUTINE;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return ROUTINE;
        }
    }

    public int rank() {
        return ordinal();
    }
}
