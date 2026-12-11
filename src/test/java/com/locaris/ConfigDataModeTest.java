package com.locaris;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code LOCARIS_DATA_MODE} selects production (empty database, records added
 * manually) vs demo (auto-generated fictional dataset on startup).
 */
class ConfigDataModeTest {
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
    void blankPortDefaultsTo6403AndIsTrimmed() {
        assertEquals(6403, Config.parsePort(null));
        assertEquals(6403, Config.parsePort(""));
        assertEquals(6403, Config.parsePort("   "));
        assertEquals(6404, Config.parsePort("  6404  "));
        assertThrows(IllegalArgumentException.class, () -> Config.parsePort("notaport"));
    }
}
