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
    public Transaction {
        id = id == null ? "" : id;
        action = action == null ? "" : action;
        folderNumber = folderNumber == null ? "" : folderNumber;
        actor = actor == null ? "" : actor;
        borrower = borrower == null ? "" : borrower;
        department = department == null ? "" : department;
        runner = runner == null ? "" : runner;
        fromLocation = fromLocation == null ? "" : fromLocation;
        toLocation = toLocation == null ? "" : toLocation;
        // Legacy/hand-edited JSON may omit the timestamp; EPOCH keeps
        // chronological sorts null-safe instead of failing with an NPE.
        timestamp = timestamp == null ? Instant.EPOCH : timestamp;
        note = note == null ? "" : note;
    }
}
