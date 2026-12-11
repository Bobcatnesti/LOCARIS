package com.locaris;

import java.net.URL;
import java.nio.file.Files;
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
    private final boolean dataDirConfigured;

    public Config() {
        this.mode = Optional.ofNullable(System.getenv("LOCARIS_MODE"))
                .orElse("single")
                .trim()
                .toLowerCase(Locale.ROOT);
        this.dataMode = parseDataMode(System.getenv("LOCARIS_DATA_MODE"));

        String configuredNodeId = System.getenv("LOCARIS_NODE_ID");
        this.nodeId = configuredNodeId == null || configuredNodeId.isBlank()
                ? "unknown-node"
                : configuredNodeId.trim().toLowerCase(Locale.ROOT);

        String configuredNodeIp = System.getenv("LOCARIS_NODE_IP");
        this.nodeIp = configuredNodeIp == null || configuredNodeIp.isBlank()
                ? "127.0.0.1"
                : configuredNodeIp.trim();

        String configuredPort = Optional.ofNullable(System.getenv("LOCARIS_NODE_PORT")).orElse("6403");
        // Single Mode does not open a listener, so network-only configuration
        // must not prevent it from starting.
        this.nodePort = isSingleMode() ? 6403 : parsePort(configuredPort);

        String configuredDataDir = System.getenv("LOCARIS_DATA_DIR");
        this.dataDirConfigured = configuredDataDir != null && !configuredDataDir.isBlank();
        this.nodeDir = dataDirConfigured ? configuredDataDir : "./data";

        this.debug = Boolean.parseBoolean(
                Optional.ofNullable(System.getenv("LOCARIS_DEBUG"))
                        .orElse("false"));
    }

    public Path dataDirectory() {
        Path configured = Path.of(nodeDir);
        if (configured.isAbsolute()) {
            return configured.normalize();
        }
        if (!dataDirConfigured) {
            // Default (env unset): beside the launch artifact, not the
            // working directory — double-clicking the packaged jar must
            // not silently create a separate target/data database.
            Path besideCodeSource = defaultDataDirBesideCodeSource();
            if (besideCodeSource != null) {
                return besideCodeSource;
            }
        }
        return configured.toAbsolutePath().normalize();
    }

    /**
     * Default {@code data} directory next to where the code was loaded from:
     * a jar in {@code target/} or classes in {@code target/classes} (Maven /
     * IDE) resolves to the project {@code data} folder; a copied jar
     * resolves beside itself. Explicit relative {@code LOCARIS_DATA_DIR}
     * values are unaffected (cwd-relative, as configured).
     */
    private static Path defaultDataDirBesideCodeSource() {
        try {
            URL location = Config.class.getProtectionDomain().getCodeSource().getLocation();
            if (location == null) {
                return null;
            }
            Path source = Path.of(location.toURI());
            Path dir = Files.isDirectory(source) ? source : source.getParent();
            if (dir == null || dir.getFileName() == null) {
                return null;
            }
            for (Path segment : dir) {
                if (segment != null && segment.toString().equals(".m2")) {
                    // Installed artifact in the local Maven repository: fall
                    // back to the working-directory default instead of
                    // resolving data inside ~/.m2.
                    return null;
                }
            }
            String name = dir.getFileName().toString();
            if (name.equals("classes") || name.equals("test-classes") || name.equals("main")) {
                // Maven target/classes, tests, or Eclipse bin/main: the
                // project root is two levels up.
                Path parent = dir.getParent();
                Path root = parent == null ? null : parent.getParent();
                return root == null ? null : root.resolve("data");
            }
            if (name.equals("target") || name.equals("bin")) {
                Path root = dir.getParent();
                return root == null ? null : root.resolve("data");
            }
            return dir.resolve("data");
        } catch (Exception e) {
            System.err.println("LOCARIS: could not resolve the data directory beside the launch "
                    + "artifact (" + e + "); falling back to ./data.");
            return null;
        }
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
