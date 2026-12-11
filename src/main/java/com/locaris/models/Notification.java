package com.locaris.models;

import java.time.Instant;

/** One in-app notification addressed to a single employee account. */
public record Notification(
        String id,
        String recipientEmployeeId,
        String type,
        String folderNumber,
        String message,
        Instant createdAt,
        Instant readAt
) {
    public Notification {
        id = id == null ? "" : id;
        recipientEmployeeId = recipientEmployeeId == null ? "" : recipientEmployeeId;
        type = type == null ? "" : type;
        folderNumber = folderNumber == null ? "" : folderNumber;
        message = message == null ? "" : message;
    }

    public boolean unread() {
        return readAt == null;
    }

    public Notification markedRead(Instant at) {
        return new Notification(id, recipientEmployeeId, type, folderNumber, message, createdAt, at);
    }
}
