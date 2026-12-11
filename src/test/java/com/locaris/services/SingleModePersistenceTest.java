package com.locaris.services;

import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SingleModePersistenceTest {
    @TempDir
    Path dataDir;

    @Test
    void createsAndReadsLocalRecordsAfterReopeningStorage() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);

        Shelf shelf = shelves.create("A-01", 50, 60, "admin");
        Patient patient = patients.create("P-00001", "Ada Lovelace", LocalDate.of(1815, 12, 10), "", "", "admin");
        archive.create(patient.id(), "F-00001", shelf.code(), "admin");

        Storage reopened = new Storage(dataDir);
        reopened.initialize();
        assertEquals(1, reopened.readList(Storage.PATIENTS, Patient.class).size());
        assertEquals("F-00001", reopened.readList(Storage.FOLDERS, com.locaris.models.FolderRecord.class).get(0).folderNumber());
        assertEquals(1, new ShelfService(reopened).views().get(0).occupied());
    }

    @Test
    void checkoutReturnAndOverdueStateAreRecorded() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        shelves.create("B-01", 50, 60, "admin");
        Patient patient = patients.create("P-00002", "Grace Hopper", null, "", "", "admin");
        archive.create(patient.id(), "F-00002", "B-01", "admin");

        var checkedOut = circulation.checkout("F-00002", "Dr. Reed", "Ward A", "Runner 1",
                LocalDate.now().minusDays(1), "admin");
        assertEquals(FolderStatus.BORROWED, checkedOut.status());
        assertEquals(1, new DashboardService(storage, shelves).stats().overdue());
        assertThrows(IllegalArgumentException.class, () -> circulation.checkout("F-00002", "Other", "Ward B", "", LocalDate.now(), "admin"));

        var returned = circulation.returnFolder("F-00002", "Runner 1", "admin");
        assertEquals(FolderStatus.ON_SHELF, returned.status());
        assertEquals(0, new DashboardService(storage, shelves).stats().borrowed());
        assertTrue(storage.readEvents().stream().anyMatch(node -> "CHECKOUT".equals(node.get("action").asText())));
        assertTrue(storage.readEvents().stream().anyMatch(node -> "RETURN".equals(node.get("action").asText())),
                "Return must append a RETURN audit event.");
    }

    @Test
    void authenticationHashesPasswordsAndSupportsRecovery() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        auth.register("records", "Records Clerk", "Clerk", "correct-horse", "recovery-code");

        assertTrue(auth.authenticate("records", "correct-horse").isPresent());
        assertFalse(auth.authenticate("records", "wrong-password").isPresent());
        assertThrows(IllegalArgumentException.class, () -> auth.register("records", "Duplicate", "Clerk", "correct-horse", "recovery-code"));

        auth.recover("records", "recovery-code", "new-password", "replacement-recovery");
        assertTrue(auth.authenticate("records", "new-password").isPresent());
        assertThrows(IllegalArgumentException.class,
                () -> auth.recover("records", "recovery-code", "another-password", "another-recovery"),
                "The pre-rotation recovery code must no longer work.");

        var stored = storage.readList(Storage.EMPLOYEES, com.locaris.models.Employee.class).get(0);
        assertNotNull(stored.passwordHash());
        assertTrue(stored.passwordHash().startsWith("pbkdf2-sha256$120000$"),
                "Passwords must be stored as PBKDF2 hashes: " + stored.passwordHash());
        assertFalse(stored.passwordHash().contains("new-password"));
        assertTrue(stored.recoveryHash().startsWith("pbkdf2-sha256$120000$"),
                "Recovery codes must be stored as PBKDF2 hashes.");
        assertFalse(stored.recoveryHash().contains("replacement-recovery"));
    }

    @Test
    void emptyRecordFileFailsClearlyInsteadOfLookingLikeAnEmptyStore() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        Files.writeString(storage.recordPath(Storage.PATIENTS), "");

        var error = assertThrows(java.io.IOException.class,
                () -> storage.readList(Storage.PATIENTS, Patient.class));
        assertTrue(error.getMessage().contains("Empty JSON file"));

        Files.writeString(storage.recordPath(Storage.PATIENTS), "null");
        error = assertThrows(java.io.IOException.class,
                () -> storage.readList(Storage.PATIENTS, Patient.class));
        assertTrue(error.getMessage().contains("Expected array or object"));
    }

    @Test
    void shutdownBackupIncludesRecordsAuditAndConfiguration() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        storage.backup();

        try (var files = Files.list(dataDir.resolve("backups"))) {
            var all = files.toList();
            assertEquals(11, all.size(),
                    "Records (7), audit (1), config (2), and the completion marker are all backed up.");
            assertTrue(all.stream().anyMatch(file -> file.getFileName().toString().endsWith(".complete")),
                    "A completed snapshot carries its .complete marker.");
        }
    }

    @Test
    void circulationUsesInjectedClock() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        var admin = new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        var clock = new com.locaris.acceptance.MutableClock(java.time.Instant.parse("2026-01-05T09:00:00Z"));
        PolicyService policies = new PolicyService(storage, clock);
        policies.update(admin, new PolicyService.Policies(3, 7, 7, 6, 24, 24, 50, 60, 10));
        CirculationService circulation = new CirculationService(storage, archive, clock, policies);
        shelves.create("B-01", 50, 60, "admin");
        Patient patient = patients.create("P-00002", "Grace Hopper", null, "", "", "admin");
        archive.create(patient.id(), "F-00002", "B-01", "admin");

        var checkedOut = circulation.checkout("F-00002", "Dr. Reed", "Ward A", "", null, "admin");

        assertEquals(java.time.LocalDate.of(2026, 1, 5), checkedOut.lastActivity());
        assertEquals(java.time.LocalDate.of(2026, 1, 15), checkedOut.dueDate(),
                "Default due date is clock-date + policy loanDays (10).");
        var transaction = storage.readList(Storage.TRANSACTIONS, com.locaris.models.Transaction.class).stream()
                .filter(t -> "CHECKOUT".equals(t.action())).findFirst().orElseThrow();
        assertEquals(java.time.Instant.parse("2026-01-05T09:00:00Z"), transaction.timestamp());
    }

    @Test
    void unknownJsonFieldsAreIgnoredOnRead() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        patients.create("P-00009", "Future Field", null, "", "", "admin");

        Path file = storage.recordPath(Storage.PATIENTS);
        String json = Files.readString(file).replace("\"fullName\"", "\"zzzFuture\":1,\"fullName\"");
        Files.writeString(file, json);

        var loaded = new PatientService(storage).list();
        assertEquals(1, loaded.size());
        assertEquals("Future Field", loaded.get(0).fullName());
    }
}
