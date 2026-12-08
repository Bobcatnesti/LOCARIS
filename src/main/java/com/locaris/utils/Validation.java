package com.locaris.utils;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

public final class Validation {
    private Validation() {
    }

    public static String required(String value, String label) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(label + " is required.");
        }
        return normalized;
    }

    public static String optional(String value) {
        return value == null ? "" : value.trim();
    }

    public static LocalDate date(String value, String label, boolean required) {
        String normalized = optional(value);
        if (normalized.isEmpty() && !required) {
            return null;
        }
        try {
            return LocalDate.parse(required(normalized, label));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(label + " must use YYYY-MM-DD.");
        }
    }

    public static int positiveInt(String value, String label) {
        try {
            int parsed = Integer.parseInt(required(value, label));
            if (parsed < 1) {
                throw new IllegalArgumentException(label + " must be at least 1.");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a whole number.");
        }
    }
}
