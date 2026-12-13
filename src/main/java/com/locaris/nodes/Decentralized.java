package com.locaris.nodes;

import com.locaris.Config;
import com.locaris.core.LocarisApplication;

import java.io.IOException;

/** Decentralized (JGit) mode entry point; composition lives in ModeStores/JGitMode. */
public class Decentralized {
    public static void start(Config config) throws IOException {
        try (LocarisApplication application = LocarisApplication.initialize(config)) {
            application.run();
        }
    }
}
