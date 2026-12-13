package com.locaris.sync.remote;

import com.locaris.Config;

import java.io.IOException;

/** Centralized master server; the socket implementation lands in Phase 7. */
public final class CentralServer {
    private CentralServer() {
    }

    public static void start(Config config) throws IOException {
        throw new UnsupportedOperationException(
                "Centralized master server is not available yet; see docs/UI_ROLE_REDESIGN_PLAN.md Phase 7.");
    }
}
