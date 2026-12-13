package com.locaris.sync;

import java.io.IOException;
import java.util.List;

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

    /** Repo-relative conflicted files awaiting resolution (empty when none). */
    default List<String> conflictedFiles() {
        return status().conflictedFiles();
    }

    /** Resolves one conflicted file: theirs=true takes the remote side, false keeps ours. */
    default void resolveConflict(String file, boolean takeTheirs) throws IOException {
    }

    /** Aborts an in-progress merge, returning to the pre-merge HEAD state. */
    default void abortMerge() throws IOException {
    }
}
