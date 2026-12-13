package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.storage.ModeStores;

import java.io.IOException;

/** Centralized-client composition entry point; the remote store lands in Phase 7. */
public final class RemoteMode {
    private RemoteMode() {
    }

    public static ModeStores.Composed create(Config config) throws IOException {
        throw new UnsupportedOperationException(
                "Centralized client mode is not available yet; see docs/UI_ROLE_REDESIGN_PLAN.md Phase 7.");
    }
}
