package com.locaris.sync;

import java.time.Instant;
import java.util.List;

/**
 * Read-only snapshot of a node's sync state for the Sync status screen.
 * Screens render this; they never learn which transport produced it.
 * {@code conflictedFiles} holds repo-relative paths awaiting resolution
 * (decentralized merge conflicts; empty for other transports).
 */
public record SyncStatus(
        String mode,
        String nodeId,
        boolean configured,
        String remote,
        String lastResult,
        Instant lastSyncAt,
        boolean conflict,
        String detail,
        List<String> conflictedFiles
) {
    public SyncStatus {
        conflictedFiles = conflictedFiles == null ? List.of() : List.copyOf(conflictedFiles);
    }

    public static SyncStatus unconfigured(String mode, String nodeId) {
        return new SyncStatus(mode, nodeId, false, "", "not configured", null, false, "", List.of());
    }
}
