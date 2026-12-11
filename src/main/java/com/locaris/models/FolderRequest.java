package com.locaris.models;

import java.time.Instant;

/**
 * A request for a patient folder. Requests are queued separately from
 * checkout: a direct checkout is still allowed, but it auto-closes a matching
 * request. When a borrowed folder is returned, the first reserved-on-return
 * request becomes a time-limited reservation.
 */
public record FolderRequest(
        String id,
        String folderNumber,
        String requesterEmployeeId,
        String requesterName,
        String department,
        RequestPriority priority,
        RequestStatus status,
        boolean reserveOnReturn,
        String runner,
        String reason,
        Instant createdAt,
        Instant updatedAt,
        Instant reservedUntil,
        Instant fulfilledAt
) {
    public FolderRequest {
        id = id == null ? "" : id;
        folderNumber = folderNumber == null ? "" : folderNumber;
        requesterEmployeeId = requesterEmployeeId == null ? "" : requesterEmployeeId;
        requesterName = requesterName == null ? "" : requesterName;
        department = department == null ? "" : department;
        priority = priority == null ? RequestPriority.ROUTINE : priority;
        status = status == null ? RequestStatus.QUEUED : status;
        runner = runner == null ? "" : runner;
        reason = reason == null ? "" : reason;
        // Legacy/hand-edited JSON may omit these; EPOCH keeps queue ordering
        // null-safe. reservedUntil/fulfilledAt stay nullable by design.
        createdAt = createdAt == null ? Instant.EPOCH : createdAt;
        updatedAt = updatedAt == null ? Instant.EPOCH : updatedAt;
    }

    public boolean active() {
        return status.active();
    }

    public FolderRequest withStatus(RequestStatus next, Instant at, String nextReason) {
        return new FolderRequest(id, folderNumber, requesterEmployeeId, requesterName, department,
                priority, next, reserveOnReturn, runner,
                nextReason == null ? reason : nextReason, createdAt, at, reservedUntil, fulfilledAt);
    }

    public FolderRequest withReservedUntil(Instant until, Instant at) {
        return new FolderRequest(id, folderNumber, requesterEmployeeId, requesterName, department,
                priority, RequestStatus.RESERVED, reserveOnReturn, runner, reason, createdAt, at, until,
                fulfilledAt);
    }

    public FolderRequest withFulfilled(String nextRunner, Instant at) {
        return new FolderRequest(id, folderNumber, requesterEmployeeId, requesterName, department,
                priority, RequestStatus.FULFILLED, reserveOnReturn, nextRunner, reason, createdAt, at,
                reservedUntil, at);
    }
}
