package com.locaris;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Runtime configuration for a LOCARIS node.
 *
 * <p>Data mode is separate from operating mode: {@code production} (default)
 * starts with an empty database (bootstrap administrator only; real records
 * are added manually), while {@code demo} auto-generates the deterministic
 * fictional demo dataset on startup via {@code DemoDataSeeder}.</p>
 */
public final class Config {

    public static final String DATA_MODE_PRODUCTION = "production";
    public static final String DATA_MODE_DEMO = "demo";

    public final String mode;
    public final String nodeId;
    public final String nodeIp;
    public final int nodePort;
    public final String nodeDir;
    public final String dataMode;
    public final boolean debug;

    public Config() {
        this.mode = Optional.ofNullable(System.getenv("LOCARIS_MODE"))
                .orElse("single")
                .toLowerCase(Locale.ROOT);
        this.dataMode = parseDataMode(System.getenv("LOCARIS_DATA_MODE"));

        this.nodeId = Optional.ofNullable(System.getenv("LOCARIS_NODE_ID"))
                .orElse("unknown-node")
                .toLowerCase(Locale.ROOT);

        this.nodeIp = Optional.ofNullable(System.getenv("LOCARIS_NODE_IP"))
                .orElse("127.0.0.1");

        String configuredPort = Optional.ofNullable(System.getenv("LOCARIS_NODE_PORT")).orElse("6403");
        // Single Mode does not open a listener, so network-only configuration
        // must not prevent it from starting.
        this.nodePort = isSingleMode() ? 6403 : parsePort(configuredPort);

        this.nodeDir = Optional.ofNullable(System.getenv("LOCARIS_DATA_DIR"))
                .orElse("./data");

        this.debug = Boolean.parseBoolean(
                Optional.ofNullable(System.getenv("LOCARIS_DEBUG"))
                        .orElse("false"));
    }

    public Path dataDirectory() {
        return Path.of(nodeDir).toAbsolutePath().normalize();
    }

    public boolean isSingleMode() {
        return "single".equals(mode);
    }

    /** Demo mode auto-generates the fictional demo dataset on startup. */
    public boolean isDemoMode() {
        return DATA_MODE_DEMO.equals(dataMode);
    }

    /** Production mode starts empty; records are added manually. */
    public boolean isProductionMode() {
        return DATA_MODE_PRODUCTION.equals(dataMode);
    }

    /** Parses {@code LOCARIS_DATA_MODE}; unset/blank means production. */
    public static String parseDataMode(String value) {
        if (value == null || value.isBlank()) {
            return DATA_MODE_PRODUCTION;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (DATA_MODE_PRODUCTION.equals(normalized) || DATA_MODE_DEMO.equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException(
                "LOCARIS_DATA_MODE must be 'production' or 'demo', was: " + value);
    }

    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            if (port < 1 || port > 65_535) {
                throw new IllegalArgumentException("LOCARIS_NODE_PORT must be between 1 and 65535");
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid LOCARIS_NODE_PORT: " + value, e);
        }
    }
}
