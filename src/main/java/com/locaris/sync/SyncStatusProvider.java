package com.locaris.sync;

import java.io.IOException;

/**
 * Sync seam consumed by the TUI (Phase 5): a snapshot for display plus an
 * optional on-demand sync. Single Mode installs no provider (null), so
 * the Sync screen simply does not exist there.
 */
public interface SyncStatusProvider {
    SyncStatus status();

    /** Runs one sync cycle now if this provider supports it; default is a no-op. */
    default void syncNow() throws IOException {
    }
}
