package com.locaris.utils;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

public final class Validation {
    private Validation() {
    }

    public static String required(String value, String label) {
        String normalized = normalize(value);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(label + " is required.");
        }
        return normalized;
    }

    public static String optional(String value) {
        return normalize(value);
    }

    public static LocalDate date(String value, String label, boolean required) {
        String normalized = optional(value);
        if (normalized.isEmpty() && !required) {
            return null;
        }
        String text = required(normalized, label);
        // Strict YYYY-MM-DD: LocalDate.parse alone also accepts signed or
        // extended years such as +10000-01-01.
        if (!text.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new IllegalArgumentException(label + " must use YYYY-MM-DD.");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(label + " must use YYYY-MM-DD.", e);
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

    /** Unicode-aware trim: {@code strip()} plus NBSP variants, which Java whitespace checks exclude. */
    private static String normalize(String value) {
        return value == null ? "" : value.replace('\u00A0', ' ').replace('\u2007', ' ')
                .replace('\u202F', ' ').replace('\uFEFF', ' ').strip();
    }
}
