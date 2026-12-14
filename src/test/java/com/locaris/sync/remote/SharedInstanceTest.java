package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.modules.LocarisApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrent instances on one data directory: the first starter owns
 * the store (direct local storage + loopback owner server), later
 * starters attach as clients to that same store, and an attached
 * instance survives an owner restart by re-reading the endpoint file.
 */
class SharedInstanceTest {
    @TempDir
    Path root;

    private static Config singleConfig(Path dir, String nodeId) {
        return new Config(env -> switch (env) {
            case "LOCARIS_DATA_DIR" -> dir.toString();
            case "LOCARIS_NODE_ID" -> nodeId;
            case "LOCARIS_DATA_MODE" -> "production";
            default -> null;
        });
    }

    @Test
    void tryAcquireReportsHeldLockWithinSameJvm() throws Exception {
        Path dir = root.resolve("lockprobe");
        java.nio.file.Files.createDirectories(dir);
        LocarisApplication.InstanceLock first = LocarisApplication.tryAcquireSingleInstanceLock(dir);
        assertNotNull(first);
        try {
            assertNull(LocarisApplication.tryAcquireSingleInstanceLock(dir),
                    "second starter in same JVM must see the lock as held");
        } finally {
            first.close();
        }
        LocarisApplication.InstanceLock again = LocarisApplication.tryAcquireSingleInstanceLock(dir);
        assertNotNull(again);
        again.close();
    }

    @Test
    void concurrentInstancesShareOneStore() throws Exception {
        Path dir = root.resolve("shared");
        LocarisApplication owner = LocarisApplication.initialize(singleConfig(dir, "owner-node"));
        LocarisApplication attached = null;
        try {
            attached = LocarisApplication.initialize(singleConfig(dir, "attached-node"));
            assertNotNull(owner.backend().localStorage());
            assertNull(attached.backend().localStorage(),
                    "attached instance must be store-only over the owner's loopback store");
            assertNotNull(attached.backend().syncProvider());

            attached.backend().patients().create("P-10001", "Attached Patient",
                    LocalDate.of(1990, 1, 1), "", "", "admin");
            assertTrue(owner.backend().patients().list().stream()
                    .anyMatch(patient -> patient.patientNumber().equals("P-10001")));

            owner.backend().shelves().create("A-01", 50, 60, "admin");
            assertTrue(attached.backend().shelves().list().stream()
                    .anyMatch(shelf -> shelf.code().equals("A-01")));

            attached.close();
            attached = null;
            assertEquals(1, owner.backend().patients().list().size(),
                    "owner keeps serving after the attached instance closes");
        } finally {
            if (attached != null) {
                attached.close();
            }
            owner.close();
        }
    }

    @Test
    void attachedInstanceSurvivesOwnerRestart() throws Exception {
        Path dir = root.resolve("shared-restart");
        LocarisApplication owner = LocarisApplication.initialize(singleConfig(dir, "owner-node"));
        LocarisApplication attached = LocarisApplication.initialize(singleConfig(dir, "attached-node"));
        LocarisApplication restartedOwner = null;
        try {
            attached.backend().patients().create("P-20001", "Before Restart",
                    LocalDate.of(1985, 5, 5), "", "", "admin");
            assertTrue(owner.backend().patients().list().stream()
                    .anyMatch(patient -> patient.patientNumber().equals("P-20001")));

            owner.close();
            owner = null;

            restartedOwner = LocarisApplication.initialize(singleConfig(dir, "owner-node-2"));
            // The still-open attached instance reconnects to the new owner
            // (new ephemeral port) by re-reading owner.json.
            attached.backend().patients().create("P-20002", "After Restart",
                    LocalDate.of(1992, 2, 2), "", "", "admin");
            List<String> numbers = restartedOwner.backend().patients().list().stream()
                    .map(patient -> patient.patientNumber()).sorted().toList();
            assertEquals(List.of("P-20001", "P-20002"), numbers);
        } finally {
            attached.close();
            if (restartedOwner != null) {
                restartedOwner.close();
            }
            if (owner != null) {
                owner.close();
            }
        }
    }
}
