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
}
