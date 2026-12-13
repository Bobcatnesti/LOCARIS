package com.locaris.sync.jgit;

import com.locaris.Config;
import com.locaris.storage.ModeStores;

import java.io.IOException;

/** Decentralized composition entry point; the JGit store lands in Phase 6. */
public final class JGitMode {
    private JGitMode() {
    }

    public static ModeStores.Composed create(Config config) throws IOException {
        throw new UnsupportedOperationException(
                "Decentralized (JGit) mode is not available yet; see docs/UI_ROLE_REDESIGN_PLAN.md Phase 6.");
    }
}
