package com.locaris.models;

import java.util.Locale;

/** Queue urgency. Lower rank wins first, then the oldest request. */
public enum RequestPriority {
    EMERGENCY,
    URGENT,
    ROUTINE;

    /**
     * Parses a priority label. Blank means {@link #ROUTINE}; unknown values
     * are rejected instead of being silently downgraded, so a typo such as
     * "Emergancy" cannot quietly deprioritize an emergency request.
     */
    public static RequestPriority parse(String value) {
        if (value == null || value.isBlank()) return ROUTINE;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Priority must be Emergency, Urgent, or Routine: " + value, e);
        }
    }

    public int rank() {
        return ordinal();
    }
}
