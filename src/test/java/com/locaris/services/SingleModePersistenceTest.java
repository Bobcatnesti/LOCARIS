package com.locaris.services;

import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.auth.PasswordService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;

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
    void transferRecordsWardRunnerAndPreservesBorrowerLoan() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        shelves.create("B-01", 50, 60, "admin");
        Patient patient = patients.create("P-00003", "Grace Hopper", null, "", "", "admin");
        archive.create(patient.id(), "F-00003", "B-01", "admin");

        var dueDate = LocalDate.now().plusDays(7);
        var checkedOut = circulation.checkout("F-00003", "Dr. Reed", "Ward A", "Runner 1", dueDate, "admin");
        assertEquals(FolderStatus.BORROWED, checkedOut.status());

        // The caller-supplied fromDepartment must match the stored department
        // ("Ward A", compared case-insensitively after trim); the audit origin
        // recorded is always the stored department.
        var transferred = circulation.transfer("F-00003", "ward a", "Ward B", "Runner 2", "admin");

        assertEquals("Ward B", transferred.department());
        assertEquals("Dr. Reed", transferred.borrower());
        assertEquals(FolderStatus.BORROWED, transferred.status());
        assertEquals(dueDate, transferred.dueDate());
        assertEquals("Runner 2", transferred.runner());

        var persisted = storage.readList(Storage.FOLDERS, com.locaris.models.FolderRecord.class).stream()
                .filter(f -> "F-00003".equals(f.folderNumber())).findFirst().orElseThrow();
        assertEquals("Ward B", persisted.department());
        assertEquals("Runner 2", persisted.runner());

        var transfer = storage.readList(Storage.LOGS, com.locaris.models.LogEntry.class).stream()
                .filter(t -> "TRANSFER".equals(t.action())).findFirst().orElseThrow();
        assertEquals("F-00003", transfer.folderNumber());
        assertEquals("Ward A", transfer.fromLocation());
        assertEquals("Ward B", transfer.toLocation());
        assertEquals("Ward B", transfer.department());
        assertEquals("Runner 2", transfer.runner());
        assertEquals("Dr. Reed", transfer.borrower());
        assertEquals("admin", transfer.actor());
        assertEquals("Ward transfer: Ward A -> Ward B", transfer.note());
        assertTrue(transfer.note().contains("Ward A") && transfer.note().contains("Ward B"),
                "TRANSFER note (Logs DETAIL) must show the route: " + transfer.note());
        assertTrue(storage.readEvents().stream().anyMatch(node -> "TRANSFER".equals(node.get("action").asText())),
                "Transfer must append a TRANSFER audit event.");

        // Blank supplied from-ward keeps current behavior: stored department is used.
        var transferredAgain = circulation.transfer("F-00003", "", "Ward C", "", "admin");
        assertEquals("Ward C", transferredAgain.department());
        assertEquals("Runner 2", transferredAgain.runner(),
                "Blank runner must preserve the current runner.");
        assertEquals("Dr. Reed", transferredAgain.borrower());
        assertEquals(FolderStatus.BORROWED, transferredAgain.status());
        assertEquals(dueDate, transferredAgain.dueDate());

        var secondTransfer = storage.readList(Storage.LOGS, com.locaris.models.LogEntry.class).stream()
                .filter(t -> "TRANSFER".equals(t.action()) && "Ward C".equals(t.toLocation()))
                .findFirst().orElseThrow();
        assertEquals("Ward B", secondTransfer.fromLocation());
        assertEquals("Runner 2", secondTransfer.runner());
        assertEquals("Dr. Reed", secondTransfer.borrower());
        assertEquals("Ward transfer: Ward B -> Ward C", secondTransfer.note());
    }

    @Test
    void transferRejectsOnShelfFolderBlankDestinationAndMismatchedFromWard() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        shelves.create("B-01", 50, 60, "admin");
        Patient patient = patients.create("P-00004", "Grace Hopper", null, "", "", "admin");
        archive.create(patient.id(), "F-00004", "B-01", "admin");

        var onShelfError = assertThrows(IllegalArgumentException.class,
                () -> circulation.transfer("F-00004", "", "Ward B", "Runner 2", "admin"));
        assertTrue(onShelfError.getMessage().contains("not checked out"));
        var stillOnShelf = storage.readList(Storage.FOLDERS, com.locaris.models.FolderRecord.class).stream()
                .filter(f -> "F-00004".equals(f.folderNumber())).findFirst().orElseThrow();
        assertEquals(FolderStatus.ON_SHELF, stillOnShelf.status());

        var dueDate = LocalDate.now().plusDays(7);
        circulation.checkout("F-00004", "Dr. Reed", "Ward A", "Runner 1", dueDate, "admin");

        assertThrows(IllegalArgumentException.class,
                () -> circulation.transfer("F-00004", "Ward A", "", "Runner 2", "admin"));
        assertThrows(IllegalArgumentException.class,
                () -> circulation.transfer("F-00004", "Ward A", null, "Runner 2", "admin"));

        var mismatchedFromError = assertThrows(IllegalArgumentException.class,
                () -> circulation.transfer("F-00004", "Ward Z", "Ward B", "Runner 2", "admin"));
        assertTrue(mismatchedFromError.getMessage().contains("currently in Ward A, not Ward Z"),
                "Mismatched from-ward message must name stored and supplied wards: "
                        + mismatchedFromError.getMessage());

        var persisted = storage.readList(Storage.FOLDERS, com.locaris.models.FolderRecord.class).stream()
                .filter(f -> "F-00004".equals(f.folderNumber())).findFirst().orElseThrow();
        assertEquals(FolderStatus.BORROWED, persisted.status());
        assertEquals("Ward A", persisted.department());
        assertEquals("Runner 1", persisted.runner());
        assertEquals("Dr. Reed", persisted.borrower());
        assertEquals(dueDate, persisted.dueDate());
        assertTrue(storage.readList(Storage.LOGS, com.locaris.models.LogEntry.class).stream()
                .noneMatch(t -> "TRANSFER".equals(t.action())),
                "Rejected transfers must not record a TRANSFER logEntry.");
        assertFalse(storage.readEvents().stream().anyMatch(node -> "TRANSFER".equals(node.get("action").asText())),
                "Rejected transfers must not append a TRANSFER audit event.");
    }

    @Test
    void authenticationHashesPasswordsAndSupportsRecovery() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        EmployeeService employees = new EmployeeService(storage);
        var admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        AuthenticationService auth = new AuthenticationService(storage);
        var pending = auth.register("records", "Records Clerk", "Clerk", "correct-horse", "recovery-code");

        assertFalse(pending.active(),
                "Self-registered accounts must start pending (inactive) until an admin activates them.");
        assertFalse(auth.authenticate("records", "correct-horse").isPresent(),
                "A pending account must not sign in before admin activation.");

        employees.setActive(admin, pending.id(), true);

        assertTrue(auth.authenticate("records", "correct-horse").isPresent());
        assertFalse(auth.authenticate("records", "wrong-password").isPresent());
        assertThrows(IllegalArgumentException.class, () -> auth.register("records", "Duplicate", "Clerk", "correct-horse", "recovery-code"));

        auth.recover("records", "recovery-code", "new-password", "replacement-recovery");
        assertTrue(auth.authenticate("records", "new-password").isPresent());
        assertThrows(IllegalArgumentException.class,
                () -> auth.recover("records", "recovery-code", "another-password", "another-recovery"),
                "The pre-rotation recovery code must no longer work.");

        var stored = storage.readList(Storage.EMPLOYEES, com.locaris.models.Employee.class).stream()
                .filter(employee -> employee.username().equals("records"))
                .findFirst().orElseThrow();
        assertNotNull(stored.passwordHash());
        assertTrue(stored.passwordHash().startsWith("pbkdf2-sha256$600000$"),
                "Passwords must be stored as PBKDF2 hashes: " + stored.passwordHash());
        assertFalse(stored.passwordHash().contains("new-password"));
        assertTrue(stored.recoveryHash().startsWith("pbkdf2-sha256$600000$"),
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
        var logEntry = storage.readList(Storage.LOGS, com.locaris.models.LogEntry.class).stream()
                .filter(t -> "CHECKOUT".equals(t.action())).findFirst().orElseThrow();
        assertEquals(java.time.Instant.parse("2026-01-05T09:00:00Z"), logEntry.timestamp());
    }

    @Test
    void readListFiltersJsonNullElementsInArrayAndKeyedObjectShapes() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();

        Files.writeString(storage.recordPath(Storage.PATIENTS), """
                [null,
                 {"id":"patient-1","patientNumber":"P-00001","fullName":"Ada Lovelace",
                  "dateOfBirth":null,"phone":"","notes":"","createdAt":"2025-01-01T00:00:00Z"},
                 null]
                """);
        var loaded = storage.readList(Storage.PATIENTS, Patient.class);
        assertEquals(1, loaded.size(), "Null array elements must not reach services that dereference records.");
        assertEquals("P-00001", loaded.get(0).patientNumber());

        // The pre-array keyed-object shape takes the same tolerance path.
        Files.writeString(storage.recordPath(Storage.PATIENTS), """
                {"dropped":null,
                 "patient-1":{"id":"patient-1","patientNumber":"P-00001","fullName":"Ada Lovelace",
                  "dateOfBirth":null,"phone":"","notes":"","createdAt":"2025-01-01T00:00:00Z"}}
                """);
        loaded = storage.readList(Storage.PATIENTS, Patient.class);
        assertEquals(1, loaded.size(), "Null keyed-object values must not reach services either.");
        assertEquals("Ada Lovelace", loaded.get(0).fullName());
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

    @Test
    void corruptRecordFileFailsInitializeWithoutCreatingBackupSnapshot() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        storage.backup();
        long snapshotsBefore;
        try (var files = Files.list(dataDir.resolve("backups"))) {
            snapshotsBefore = files.count();
        }
        assertTrue(snapshotsBefore > 0, "Precondition: a good snapshot exists.");

        Files.writeString(storage.recordPath(Storage.PATIENTS), "{ not valid json");

        var error = assertThrows(java.io.IOException.class, () -> new Storage(dataDir).initialize());
        assertTrue(error.getMessage().contains("invalid JSON"),
                "Corrupt-record launch must fail with the restore instruction: " + error.getMessage());

        try (var files = Files.list(dataDir.resolve("backups"))) {
            assertEquals(snapshotsBefore, files.count(),
                    "A failed initialize on corrupt data must create no new backup snapshot.");
        }
    }

    @Test
    void readEventsToleratesTornLastLineButRejectsCorruptMiddleLine() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();

        // Torn final append (crash/full disk mid-line): tolerated, prior events survive.
        Files.writeString(storage.eventPath(Storage.AUDIT),
                "{\"action\":\"ONE\"}\n{\"action\":\"TWO\"}\n{\"action\":\"TORN\"");
        var events = storage.readEvents();
        assertEquals(2, events.size());
        assertEquals("ONE", events.get(0).get("action").asText());
        assertEquals("TWO", events.get(1).get("action").asText());

        // Malformed line before the last non-blank line: real corruption.
        Files.writeString(storage.eventPath(Storage.AUDIT),
                "{\"action\":\"ONE\"}\nNOT JSON\n{\"action\":\"THREE\"}\n");
        var error = assertThrows(java.io.IOException.class, storage::readEvents);
        assertTrue(error.getMessage().contains("line 2"),
                "Corrupt middle event line must name its line number: " + error.getMessage());
    }

    @Test
    void byteTornUtf8TailIsToleratedLikeTornLastLine() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();

        // Crash-torn final append splitting a multi-byte UTF-8 char (0xC3 is
        // a lone lead byte with no continuation): per-line strict decoding
        // isolates it to the last non-blank line, tolerated like other torn
        // lines, instead of losing the valid event.
        byte[] valid = "{\"action\":\"ONE\"}\n".getBytes(StandardCharsets.UTF_8);
        byte[] tornPrefix = "{\"action\":\"TORN\",\"note\":\"caf".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[valid.length + tornPrefix.length + 1];
        System.arraycopy(valid, 0, bytes, 0, valid.length);
        System.arraycopy(tornPrefix, 0, bytes, valid.length, tornPrefix.length);
        bytes[bytes.length - 1] = (byte) 0xC3;
        Files.write(storage.eventPath(Storage.AUDIT), bytes);

        var events = storage.readEvents();
        assertEquals(1, events.size());
        assertEquals("ONE", events.get(0).get("action").asText());

        // Trailing blank lines after the byte-torn line do not change the
        // outcome: the torn segment is still the last non-blank line.
        byte[] withTrailingBlanks = new byte[bytes.length + 2];
        System.arraycopy(bytes, 0, withTrailingBlanks, 0, bytes.length);
        withTrailingBlanks[bytes.length] = '\n';
        withTrailingBlanks[bytes.length + 1] = '\n';
        Files.write(storage.eventPath(Storage.AUDIT), withTrailingBlanks);
        events = storage.readEvents();
        assertEquals(1, events.size());
        assertEquals("ONE", events.get(0).get("action").asText());

        // The same lone lead byte MID-FILE, inside a string with otherwise
        // valid closing JSON structure, must fail loudly: lenient REPLACE
        // decoding would silently mangle it to U+FFFD and return events.
        var corrupt = new java.io.ByteArrayOutputStream();
        corrupt.write("{\"action\":\"ONE\",\"note\":\"caf".getBytes(StandardCharsets.UTF_8));
        corrupt.write(0xC3);
        corrupt.write("\"}\n{\"action\":\"TWO\"}\n".getBytes(StandardCharsets.UTF_8));
        Files.write(storage.eventPath(Storage.AUDIT), corrupt.toByteArray());

        var error = assertThrows(java.io.IOException.class, storage::readEvents);
        assertTrue(error.getMessage().contains("line 1"),
                "Mid-file in-string byte corruption must name its line number: " + error.getMessage());
    }

    @Test
    void appendAfterTornTailPreservesLaterEvents() throws Exception {
        // Audit C1 regression: appends after a torn (unterminated,
        // incomplete) final line must not merge into the fragment and
        // lose/poison subsequent events.
        Storage storage = new Storage(dataDir);
        storage.initialize();
        Files.writeString(storage.eventPath(Storage.AUDIT),
                "{\"action\":\"ONE\"}\n{\"action\":\"TWO\"}\n{\"action\":\"THR");

        storage.appendEvent(java.util.Map.of("action", "THREE"));
        storage.appendEvent(java.util.Map.of("action", "FOUR"));

        var events = storage.readEvents();
        assertEquals(List.of("ONE", "TWO", "THREE", "FOUR"),
                events.stream().map(event -> event.get("action").asText()).toList(),
                "Events after a torn tail must all survive (fragment itself is discarded)");
    }

    @Test
    void legacy120kIterationHashStillVerifies() {
        // PBKDF2-HMAC-SHA256 of "legacy-password-123" at 120000 iterations
        // (salt bytes 0..15): pre-upgrade stored hashes must keep verifying
        // because verify() reads the iteration count from the stored hash.
        String legacy = "pbkdf2-sha256$120000$AAECAwQFBgcICQoLDA0ODw==$zaeW6dNkBLmHfp/qFqG43j8a5i5wa1bEH5EdgTJV1U8=";
        PasswordService passwords = new PasswordService();
        assertTrue(passwords.verify("legacy-password-123", legacy));
        assertFalse(passwords.verify("wrong-password", legacy));
    }
}
