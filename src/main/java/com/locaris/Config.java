package com.locaris;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/** Runtime configuration for a LOCARIS node. */
public final class Config {

    public final String mode;
    public final String nodeId;
    public final String nodeIp;
    public final int nodePort;
    public final String nodeDir;
    public final boolean debug;

    public Config() {
        this.mode = Optional.ofNullable(System.getenv("LOCARIS_MODE"))
                .orElse("single")
                .toLowerCase(Locale.ROOT);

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
