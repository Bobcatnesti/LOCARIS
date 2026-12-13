package com.locaris.core;

import com.locaris.modules.LocarisApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Only one LOCARIS process may own a data directory at a time; a second
 * startup must fail clearly instead of racing the JSON writes.
 */
class SingleInstanceLockTest {
    @TempDir
    Path dataDir;

    @Test
    void secondAcquireWhileHeldFailsWithAlreadyRunningMessage() throws Exception {
        try (var first = LocarisApplication.acquireSingleInstanceLock(dataDir)) {
            assertNotNull(first);
            IOException error = assertThrows(IOException.class,
                    () -> LocarisApplication.acquireSingleInstanceLock(dataDir));
            assertTrue(error.getMessage().contains("already running"), error.getMessage());
        }
    }

    @Test
    void lockCanBeReacquiredAfterRelease() throws Exception {
        try (var first = LocarisApplication.acquireSingleInstanceLock(dataDir)) {
            assertNotNull(first);
        }
        try (var second = LocarisApplication.acquireSingleInstanceLock(dataDir)) {
            assertNotNull(second);
        }
    }
}
