package com.locaris.storage;

import com.locaris.Config;
import com.locaris.modules.Storage;
import com.locaris.sync.SyncStatusProvider;

import java.io.IOException;

/**
 * Composition seam for operating modes (Phase 5): picks the
 * {@link RecordStore} behind the services. Screens and services never
 * branch on mode; only this factory (and the node entry points) do.
 */
public final class ModeStores {

    /**
     * Everything application wiring needs from a mode: the store services
     * talk to, the local Storage when one exists (backup/initialize),
     * an optional sync status provider for the Sync screen, and an
     * optional lifecycle to close (scheduler/git) at shutdown.
     */
    public record Composed(RecordStore store, Storage localStorage,
                           SyncStatusProvider syncProvider, AutoCloseable syncLifecycle) {
    }

    private ModeStores() {
    }

    public static Composed create(Config config) throws IOException {
        return switch (config.mode) {
            case "single" -> {
                Storage storage = new Storage(config.dataDirectory());
                yield new Composed(storage, storage, null, null);
            }
            case "decentralized" -> com.locaris.sync.jgit.JGitMode.create(config);
            case "centralized" -> {
                if (!config.isCentralizedClient()) {
                    throw new UnsupportedOperationException(
                            "Centralized master node serves records only and runs no TUI; "
                                    + "start a client with LOCARIS_CENTRALIZED_ROLE=client.");
                }
                yield com.locaris.sync.remote.RemoteMode.create(config);
            }
            default -> throw new IllegalArgumentException("Unknown LOCARIS mode: " + config.mode);
        };
    }
}
