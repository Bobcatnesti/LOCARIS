package com.locaris;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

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
    /** JGit remote for decentralized mode (blank = local-only repository); unused in single mode. */
    public final String gitRemote;
    /** Extra sync peers for decentralized mode (comma-separated env); unused in single mode. */
    public final List<String> syncPeers;
    /** HTTPS username for the JGit remote (blank = anonymous/file remotes). */
    public final String gitUsername;
    /** HTTPS password/token for the JGit remote (never persisted in the repo). */
    public final String gitPassword;
    /** Minutes between background syncs in network modes; single mode never syncs. */
    public final int syncIntervalMinutes;
    /** Centralized role: {@code master} (default, serves), {@code standby} (replicates, promotes on failure), or {@code client}. */
    public final String centralizedRole;
    /** Master host a centralized client connects to (defaults to this node's IP). */
    public final String masterHost;
    /** Master port a centralized client connects to (default 6403). */
    public final int masterPort;
    /** Ordered master candidates for clients/failover ({@code LOCARIS_MASTER_HOSTS}, host:port each); empty = {@code masterHost:masterPort} only. */
    public final List<String> masterHosts;
    /** Milliseconds without leader contact before a standby promotes itself (default 5000). */
    public final long failoverTimeoutMillis;
    /** Milliseconds between standby replication/probe polls (default 1000). */
    public final long replicationIntervalMillis;
    /** Shared centralized wire token (blank = none; required for non-loopback masters). */
    public final String masterToken;
    /** TLS keystore for a centralized master (blank = no TLS listener). */
    public final String tlsKeystore;
    /** Password for {@link #tlsKeystore}. */
    public final String tlsKeystorePassword;
    /** TLS truststore for a centralized client (blank = JVM defaults). */
    public final String tlsTruststore;
    /** Password for {@link #tlsTruststore}. */
    public final String tlsTruststorePassword;
    /** Explicit acknowledgement allowing plaintext centralized traffic on non-loopback addresses. */
    public final boolean allowPlaintext;
    private final boolean dataDirConfigured;
    private final Function<String, String> envLookup;

    public Config() {
        this(System::getenv);
    }

    /** Injectable environment (tests/embedders); production code uses {@link #Config()}. */
    public Config(Function<String, String> env) {
        this.envLookup = env;
        this.mode = parseMode(envTrimmed("LOCARIS_MODE"));
        this.dataMode = parseDataMode(envTrimmed("LOCARIS_DATA_MODE"));

        String configuredNodeId = envTrimmed("LOCARIS_NODE_ID");
        this.nodeId = configuredNodeId == null || configuredNodeId.isBlank()
                ? "unknown-node"
                : configuredNodeId.toLowerCase(Locale.ROOT);

        String configuredNodeIp = envTrimmed("LOCARIS_NODE_IP");
        this.nodeIp = configuredNodeIp == null || configuredNodeIp.isBlank()
                ? "127.0.0.1"
                : configuredNodeIp;

        String configuredPort = envTrimmed("LOCARIS_NODE_PORT");
        // Single Mode does not open a listener, so network-only configuration
        // must not prevent it from starting.
        this.nodePort = isSingleMode() ? 6403 : parsePort(configuredPort);

        String configuredDataDir = trimmedDataDir(envTrimmed("LOCARIS_DATA_DIR"));
        this.dataDirConfigured = configuredDataDir != null;
        this.nodeDir = dataDirConfigured ? configuredDataDir : "./data";

        this.debug = parseDebug(envTrimmed("LOCARIS_DEBUG"));
        this.gitRemote = parseGitRemote(envTrimmed("LOCARIS_GIT_REMOTE"));
        this.syncPeers = parseSyncPeers(envTrimmed("LOCARIS_SYNC_PEERS"));
        this.gitUsername = parseMasterToken(envTrimmed("LOCARIS_GIT_USERNAME"));
        this.gitPassword = parseMasterToken(envTrimmed("LOCARIS_GIT_PASSWORD"));
        this.syncIntervalMinutes = parseSyncIntervalMinutes(
                envTrimmed("LOCARIS_SYNC_INTERVAL_MINUTES"), isSingleMode());
        this.centralizedRole = parseCentralizedRole(envTrimmed("LOCARIS_CENTRALIZED_ROLE"));
        String configuredMasterHost = envTrimmed("LOCARIS_MASTER_HOST");
        this.masterHost = configuredMasterHost == null || configuredMasterHost.isBlank()
                ? this.nodeIp : configuredMasterHost;
        this.masterPort = parsePort(envTrimmed("LOCARIS_MASTER_PORT"));
        this.masterHosts = parseMasterHosts(envTrimmed("LOCARIS_MASTER_HOSTS"));
        this.failoverTimeoutMillis = parsePositiveLong(envTrimmed("LOCARIS_FAILOVER_TIMEOUT_MS"),
                5_000, 3_600_000, "LOCARIS_FAILOVER_TIMEOUT_MS");
        this.replicationIntervalMillis = parsePositiveLong(envTrimmed("LOCARIS_REPLICATION_INTERVAL_MS"),
                1_000, 60_000, "LOCARIS_REPLICATION_INTERVAL_MS");
        this.masterToken = parseMasterToken(envTrimmed("LOCARIS_MASTER_TOKEN"));
        this.tlsKeystore = parseMasterToken(envTrimmed("LOCARIS_TLS_KEYSTORE"));
        this.tlsKeystorePassword = parseMasterToken(envTrimmed("LOCARIS_TLS_KEYSTORE_PASSWORD"));
        this.tlsTruststore = parseMasterToken(envTrimmed("LOCARIS_TLS_TRUSTSTORE"));
        this.tlsTruststorePassword = parseMasterToken(envTrimmed("LOCARIS_TLS_TRUSTSTORE_PASSWORD"));
        this.allowPlaintext = parseDebug(envTrimmed("LOCARIS_ALLOW_PLAINTEXT"));
    }

    /** Reads an environment value once, trimmed; null when unset. */
    private String envTrimmed(String name) {
        String value = envLookup.apply(name);
        return value == null ? null : value.trim();
    }

    /** Parses {@code LOCARIS_GIT_REMOTE}; unset/blank means local-only (empty). */
    public static String parseGitRemote(String value) {
        return value == null ? "" : value.trim();
    }

    /** Parses {@code LOCARIS_SYNC_PEERS} (comma-separated); blank entries are dropped. */
    public static List<String> parseSyncPeers(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> peers = new java.util.ArrayList<>();
        for (String peer : value.split(",")) {
            String trimmed = peer.trim();
            if (!trimmed.isEmpty()) {
                peers.add(trimmed);
            }
        }
        return List.copyOf(peers);
    }

    /**
     * Parses {@code LOCARIS_SYNC_INTERVAL_MINUTES} (1–1440, default 5).
     * Single Mode never syncs, so an invalid value there falls back to
     * the default instead of blocking startup; network modes fail loudly.
     */
    public static int parseSyncIntervalMinutes(String value, boolean singleMode) {
        if (value == null || value.isBlank()) {
            return 5;
        }
        try {
            int minutes = Integer.parseInt(value.trim());
            if (minutes < 1 || minutes > 1440) {
                if (singleMode) {
                    return 5;
                }
                throw new IllegalArgumentException(
                        "LOCARIS_SYNC_INTERVAL_MINUTES must be between 1 and 1440, was: " + value);
            }
            return minutes;
        } catch (NumberFormatException invalid) {
            if (singleMode) {
                return 5;
            }
            throw new IllegalArgumentException(
                    "LOCARIS_SYNC_INTERVAL_MINUTES must be an integer between 1 and 1440, was: " + value,
                    invalid);
        }
    }

    /** Parses {@code LOCARIS_CENTRALIZED_ROLE}; unset/blank means master. */
    public static String parseCentralizedRole(String value) {
        if (value == null || value.isBlank()) {
            return "master";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!normalized.equals("master") && !normalized.equals("client") && !normalized.equals("standby")) {
            throw new IllegalArgumentException(
                    "LOCARIS_CENTRALIZED_ROLE must be 'master', 'standby' or 'client', was: " + value);
        }
        return normalized;
    }

    /**
     * Parses {@code LOCARIS_MASTER_HOSTS} (comma-separated {@code host:port}
     * candidates in preference order); blank means no explicit list.
     * Hosts may be IPv6 literals in brackets ({@code [::1]:6403}).
     */
    public static List<String> parseMasterHosts(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> hosts = new java.util.ArrayList<>();
        for (String entry : value.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int colon = trimmed.lastIndexOf(':');
            if (colon <= 0 || colon == trimmed.length() - 1) {
                throw new IllegalArgumentException(
                        "LOCARIS_MASTER_HOSTS entries must be host:port, was: " + trimmed);
            }
            String host = trimmed.substring(0, colon).trim();
            boolean bracketed = host.startsWith("[");
            if (bracketed != host.endsWith("]")) {
                throw new IllegalArgumentException(
                        "LOCARIS_MASTER_HOSTS IPv6 hosts must be bracketed, was: " + trimmed);
            }
            String bareHost = bracketed ? host.substring(1, host.length() - 1) : host;
            if (bareHost.isBlank() || bareHost.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException(
                        "LOCARIS_MASTER_HOSTS entries must have a non-blank host, was: " + trimmed);
            }
            int port = parsePort(trimmed.substring(colon + 1).trim());
            hosts.add(host + ":" + port);
        }
        return List.copyOf(hosts);
    }

    /** Parses a positive millisecond env value; unset/blank means the default. */
    public static long parsePositiveLong(String value, long defaultValue, String envName) {
        return parsePositiveLong(value, defaultValue, Long.MAX_VALUE, envName);
    }

    /** Bounded variant: values above {@code maxValue} are rejected at startup. */
    public static long parsePositiveLong(String value, long defaultValue, long maxValue, String envName) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed <= 0 || parsed > maxValue) {
                throw new IllegalArgumentException(envName + " must be between 1 and "
                        + maxValue + ", was: " + value);
            }
            return parsed;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid " + envName + ": " + value, invalid);
        }
    }

    /** Ordered master endpoints a client tries (explicit list wins; else {@code masterHost:masterPort}). */
    public List<java.net.InetSocketAddress> masterCandidates() {
        List<java.net.InetSocketAddress> candidates = new java.util.ArrayList<>();
        if (masterHosts.isEmpty()) {
            // Eager resolution (new InetSocketAddress(host, port)), not
            // createUnresolved: numeric hosts resolve locally, and a
            // resolved address never takes a proxy-DNS path at connect.
            candidates.add(new java.net.InetSocketAddress(masterHost, masterPort));
            return candidates;
        }
        for (String entry : masterHosts) {
            int colon = entry.lastIndexOf(':');
            String host = entry.substring(0, colon);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            candidates.add(new java.net.InetSocketAddress(host,
                    Integer.parseInt(entry.substring(colon + 1))));
        }
        return candidates;
    }

    /** True when {@code LOCARIS_MASTER_HOSTS} named an explicit candidate list (failover wiring). */
    public boolean masterHostsConfigured() {
        return !masterHosts.isEmpty();
    }

    /** True in standby role: replicate the leader, promote automatically on missed contact. */
    public boolean isCentralizedStandby() {
        return isCentralizedMode() && "standby".equals(centralizedRole);
    }

    /** Parses {@code LOCARIS_MASTER_TOKEN}; unset/blank means no token configured. */
    public static String parseMasterToken(String value) {
        return value == null ? "" : value.trim();
    }

    /** Parses {@code LOCARIS_MODE}; unset/blank means single mode. */
    public static String parseMode(String value) {
        if (value == null || value.isBlank()) {
            return "single";
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Trims {@code LOCARIS_DATA_DIR}; blank-after-trim means unset (null),
     * so the default beside-the-artifact directory applies.
     */
    public static String trimmedDataDir(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Parses {@code LOCARIS_DEBUG}; true/1/yes/on (case-insensitive) enable it. */
    public static boolean parseDebug(String value) {
        if (value == null) {
            return false;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.equals("true") || normalized.equals("1")
                || normalized.equals("yes") || normalized.equals("on");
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
    /** Beside-the-artifact data dir (see {@link #dataDirectory()}); also used for the pre-Config early log path. */
    static Path defaultDataDirBesideCodeSource() {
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

    public boolean isDecentralizedMode() {
        return "decentralized".equals(mode);
    }

    public boolean isCentralizedMode() {
        return "centralized".equals(mode);
    }

    /** Centralized client connects to a master; the master role itself serves and runs no TUI. */
    public boolean isCentralizedClient() {
        return isCentralizedMode() && "client".equals(centralizedRole);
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

    /** Parses {@code LOCARIS_NODE_PORT}; unset/blank means the default 6403. */
    public static int parsePort(String value) {
        if (value == null || value.isBlank()) {
            return 6403;
        }
        String trimmed = value.trim();
        try {
            int port = Integer.parseInt(trimmed);
            if (port < 1 || port > 65_535) {
                throw new IllegalArgumentException("LOCARIS_NODE_PORT must be between 1 and 65535");
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid LOCARIS_NODE_PORT: " + trimmed, e);
        }
    }
}
