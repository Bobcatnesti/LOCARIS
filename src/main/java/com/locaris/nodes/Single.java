package com.locaris.nodes;

import com.locaris.Config;
import com.locaris.core.LocarisApplication;

import java.io.IOException;

public class Single {
    public static void start() throws IOException {
        start(new Config());
    }

    public static void start(Config config) throws IOException {
        try (LocarisApplication application = LocarisApplication.initialize(config)) {
            application.run();
        }
    }
}
