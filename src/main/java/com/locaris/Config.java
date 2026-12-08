package com.locaris;

import java.util.Locale;
import java.util.Optional;

public class Config {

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

        this.nodePort = Integer.parseInt(
                Optional.ofNullable(System.getenv("LOCARIS_NODE_PORT"))
                        .orElse("6403"));

        this.nodeDir = Optional.ofNullable(System.getenv("LOCARIS_DATA_DIR"))
                .orElse("./data");

        this.debug = Boolean.parseBoolean(
                Optional.ofNullable(System.getenv("LOCARIS_DEBUG"))
                        .orElse("false"));
    }
}