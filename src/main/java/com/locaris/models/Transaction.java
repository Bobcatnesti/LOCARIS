package com.locaris.models;

import java.time.Instant;

public record Transaction(
        String id,
        String action,
        String folderNumber,
        String actor,
        String borrower,
        String department,
        String runner,
        String fromLocation,
        String toLocation,
        Instant timestamp,
        String note
) {
}
