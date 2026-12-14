package com.locaris;

import com.locaris.modules.Storage;
import com.locaris.nodes.Decentralized;
import com.locaris.modules.LocarisApplication;
import com.locaris.nodes.Single;
import com.locaris.storage.ModeStores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code LOCARIS_DATA_MODE} selects production (empty database, records added
 * manually) vs demo (auto-generated fictional dataset on startup).
 */
class ConfigDataModeTest {
    @TempDir
    Path dataDir;

    @Test
    void unsetOrBlankDefaultsToProduction() {
        assertEquals(Config.DATA_MODE_PRODUCTION, Config.parseDataMode(null));
        assertEquals(Config.DATA_MODE_PRODUCTION, Config.parseDataMode(""));
        assertEquals(Config.DATA_MODE_PRODUCTION, Config.parseDataMode("   "));
    }

    @Test
    void productionIsAcceptedCaseInsensitively() {
        assertEquals("production", Config.parseDataMode("production"));
        assertEquals("production", Config.parseDataMode("PRODUCTION"));
        assertEquals("production", Config.parseDataMode(" Production "));
    }

    @Test
    void demoIsAcceptedCaseInsensitively() {
        assertEquals("demo", Config.parseDataMode("demo"));
        assertEquals("demo", Config.parseDataMode("DEMO"));
        assertEquals("demo", Config.parseDataMode(" Demo "));
    }

    @Test
    void unknownModeIsRejectedLoudly() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> Config.parseDataMode("staging"));
        assertTrue(error.getMessage().contains("LOCARIS_DATA_MODE"), error.getMessage());
        assertTrue(error.getMessage().contains("staging"), error.getMessage());
    }

    @Test
    void blankModeDefaultsToSingle() {
        assertEquals("single", Config.parseMode(null));
        assertEquals("single", Config.parseMode(""));
        assertEquals("single", Config.parseMode("   "));
        assertEquals("single", Config.parseMode(" Single "));
    }

    @Test
    void trimmedDataDirTreatsBlankAsUnset() {
        assertEquals(null, Config.trimmedDataDir(null));
        assertEquals(null, Config.trimmedDataDir(""));
        assertEquals(null, Config.trimmedDataDir("   "));
        assertEquals("data", Config.trimmedDataDir("  data  "));
        assertEquals("/tmp/locaris-data", Config.trimmedDataDir("  /tmp/locaris-data  "));
    }

    @Test
    void debugAcceptsTruthySpellings() {
        assertTrue(Config.parseDebug("true"));
        assertTrue(Config.parseDebug("TRUE"));
        assertTrue(Config.parseDebug("1"));
        assertTrue(Config.parseDebug("yes"));
        assertTrue(Config.parseDebug("YES"));
        assertTrue(Config.parseDebug("on"));
        assertTrue(Config.parseDebug(" On "));
        assertFalse(Config.parseDebug(null));
        assertFalse(Config.parseDebug(""));
        assertFalse(Config.parseDebug("false"));
        assertFalse(Config.parseDebug("0"));
        assertFalse(Config.parseDebug("no"));
        assertFalse(Config.parseDebug("off"));
    }

    @Test
    void syncAndCentralizedConfigParsing() {
        assertEquals("", Config.parseGitRemote(null));
        assertEquals("", Config.parseGitRemote("   "));
        assertEquals("file:///srv/locaris.git", Config.parseGitRemote(" file:///srv/locaris.git "));

        assertEquals(List.of(), Config.parseSyncPeers(null));
        assertEquals(List.of(), Config.parseSyncPeers(" , ,"));
        assertEquals(List.of("peer-a", "peer-b"), Config.parseSyncPeers(" peer-a ,, peer-b "));

        assertEquals(5, Config.parseSyncIntervalMinutes(null, false));
        assertEquals(10, Config.parseSyncIntervalMinutes(" 10 ", false));
        assertEquals(5, Config.parseSyncIntervalMinutes("abc", true),
                "Single Mode never syncs: invalid interval falls back instead of blocking startup");
        assertEquals(5, Config.parseSyncIntervalMinutes("0", true),
                "Out-of-range also falls back in Single Mode (audit regression)");
        assertEquals(5, Config.parseSyncIntervalMinutes("1441", true));
        assertThrows(IllegalArgumentException.class,
                () -> Config.parseSyncIntervalMinutes("abc", false));
        assertThrows(IllegalArgumentException.class,
                () -> Config.parseSyncIntervalMinutes("0", false));

        assertEquals("", Config.parseMasterToken(null));
        assertEquals("", Config.parseMasterToken("   "));
        assertEquals("s3cret", Config.parseMasterToken(" s3cret "));

        assertEquals("master", Config.parseCentralizedRole(null));
        assertEquals("client", Config.parseCentralizedRole(" CLIENT "));
        assertThrows(IllegalArgumentException.class, () -> Config.parseCentralizedRole("worker"));
    }

    @Test
    void envInjectedConfigReadsSyncDefaultsAndMasterFallbacks() {
        Config config = new Config(Map.of(
                "LOCARIS_DATA_DIR", dataDir.toString(),
                "LOCARIS_NODE_IP", "10.0.0.9")::get);
        assertEquals("", config.gitRemote);
        assertEquals(List.of(), config.syncPeers);
        assertEquals(5, config.syncIntervalMinutes);
        assertEquals("master", config.centralizedRole);
        assertEquals("10.0.0.9", config.masterHost, "Master host defaults to this node's IP");
        assertEquals(6403, config.masterPort);
        assertEquals("", config.masterToken);
        assertFalse(config.isCentralizedClient());

        Config decentralized = new Config(Map.of(
                "LOCARIS_MODE", "decentralized",
                "LOCARIS_DATA_DIR", dataDir.toString(),
                "LOCARIS_GIT_REMOTE", " file:///srv/bare.git ",
                "LOCARIS_GIT_USERNAME", " node-user ",
                "LOCARIS_GIT_PASSWORD", "token-123",
                "LOCARIS_SYNC_INTERVAL_MINUTES", "15")::get);
        assertEquals("file:///srv/bare.git", decentralized.gitRemote);
        assertEquals("node-user", decentralized.gitUsername);
        assertEquals("token-123", decentralized.gitPassword);
        assertEquals(15, decentralized.syncIntervalMinutes);
        assertTrue(decentralized.isDecentralizedMode());
    }

    @Test
    void invalidSyncIntervalInNetworkModeFailsConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Config(Map.of(
                "LOCARIS_MODE", "decentralized",
                "LOCARIS_SYNC_INTERVAL_MINUTES", "abc")::get));
    }

    @Test
    void modeStoresSingleComposesLocalStorageWithoutSync() throws Exception {
        Config config = new Config(Map.of("LOCARIS_DATA_DIR", dataDir.toString())::get);
        ModeStores.Composed composed = ModeStores.create(config);
        assertTrue(composed.store() instanceof Storage);
        assertEquals(composed.store(), composed.localStorage());
        assertNull(composed.syncProvider());
        assertNull(composed.syncLifecycle());
        assertThrows(IllegalArgumentException.class,
                () -> ModeStores.create(new Config(Map.of("LOCARIS_MODE", "bogus")::get)));
    }

    @Test
    void singleModeBackendIsTheSingleNodeItself() throws Exception {
        Config config = new Config(Map.of(
                "LOCARIS_DATA_DIR", dataDir.resolve("single").toString())::get);
        try (LocarisApplication application = LocarisApplication.initialize(config)) {
            assertTrue(application.backend() instanceof Single,
                    "Single mode's backend must be the Single node itself");
            assertEquals("single", application.backend().mode());
            assertNull(application.backend().syncProvider());
            assertEquals(config, application.backend().config());
        }
    }

    @Test
    void decentralizedModeBackendIsTheDecentralizedNodeItself() throws Exception {
        Config config = new Config(Map.of(
                "LOCARIS_MODE", "decentralized",
                "LOCARIS_DATA_DIR", dataDir.resolve("decentralized").toString())::get);
        try (LocarisApplication application = LocarisApplication.initialize(config)) {
            assertTrue(application.backend() instanceof Decentralized,
                    "Decentralized mode's backend must be the Decentralized node itself");
            assertEquals("decentralized", application.backend().mode());
            assertNotNullBackend(application);
        }
    }

    private static void assertNotNullBackend(LocarisApplication application) {
        assertTrue(application.backend().syncProvider() != null,
                "Decentralized backend carries the JGit sync provider");
        assertTrue(application.backend().localStorage() != null);
    }

    @Test
    void shadedJarStripsDependencySignatureFiles() throws Exception {
        // Regression: signed dependency jars (JGit's ECLIPSE_*.SF/RSA) made
        // `java -jar` fail JarVerifier ("Invalid signature file digest").
        String pom = java.nio.file.Files.readString(Path.of("pom.xml"));
        assertTrue(pom.contains("META-INF/*.SF"), "shade filters must exclude signature files");
        assertTrue(pom.contains("META-INF/*.RSA"), "shade filters must exclude signature files");
    }

    @Test
    void blankPortDefaultsTo6403AndIsTrimmed() {
        assertEquals(6403, Config.parsePort(null));
        assertEquals(6403, Config.parsePort(""));
        assertEquals(6403, Config.parsePort("   "));
        assertEquals(6404, Config.parsePort("  6404  "));
        assertThrows(IllegalArgumentException.class, () -> Config.parsePort("notaport"));
    }
}
