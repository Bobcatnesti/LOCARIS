package com.locaris.nodes;

import com.locaris.Config;
import com.locaris.core.LocarisApplication;

import java.io.IOException;

/**
 * Centralized mode entry point: the master role serves records (Phase 7,
 * {@code CentralServer}); the client role runs the normal TUI against a
 * remote store composed by ModeStores.
 */
public class Centralized {
    public static void start(Config config) throws IOException {
        if (config.isCentralizedClient()) {
            try (LocarisApplication application = LocarisApplication.initialize(config)) {
                application.run();
            }
            return;
        }
        com.locaris.sync.remote.CentralServer.start(config);
    }
}
