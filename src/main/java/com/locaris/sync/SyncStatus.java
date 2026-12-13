package com.locaris.sync;

import java.time.Instant;

/**
 * Read-only snapshot of a node's sync state for the Sync status screen.
 * Screens render this; they never learn which transport produced it.
 */
public record SyncStatus(
        String mode,
        String nodeId,
        boolean configured,
        String remote,
        String lastResult,
        Instant lastSyncAt,
        boolean conflict,
        String detail
) {
    public static SyncStatus unconfigured(String mode, String nodeId) {
        return new SyncStatus(mode, nodeId, false, "", "not configured", null, false, "");
    }
}
