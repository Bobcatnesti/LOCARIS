package com.locaris.acceptance;

import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.models.Transaction;
import com.locaris.modules.Storage;
import com.locaris.services.ArchiveService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyRecordCompatibilityTest {
    @TempDir
    Path dataDir;

    @Test
    void previousRecordShapeLoadsAndGetsBackedUpBeforeUse() throws Exception {
        Storage original = new Storage(dataDir);
        original.initialize();
        Files.writeString(original.recordPath(Storage.SHELVES), """
                [{"id":"shelf-1","code":"A-01","crampedAt":50,"fullAt":60,
                  "createdAt":"2025-01-01T00:00:00Z"}]
                """);
        Files.writeString(original.recordPath(Storage.PATIENTS), """
                [{"id":"patient-1","patientNumber":"P-00001","fullName":"Legacy Patient",
                  "dateOfBirth":null,"phone":"","notes":"","createdAt":"2025-01-01T00:00:00Z"}]
                """);
        Files.writeString(original.recordPath(Storage.FOLDERS), """
                [{"id":"folder-1","patientId":"patient-1","folderNumber":"F-00001",
                  "shelfCode":"A-01","archived":false,"archiveBox":"","status":"ON_SHELF",
                  "borrower":"","department":"","runner":"","dueDate":null,
                  "lastActivity":"2025-01-01","createdAt":"2025-01-01T00:00:00Z"}]
                """);
        Files.writeString(original.recordPath(Storage.TRANSACTIONS), """
                [{"id":"tx-1","action":"CHECKOUT","folderNumber":"F-00001","actor":"admin",
                  "borrower":"Legacy Patient","department":"Ward A","runner":"",
                  "fromLocation":"A-01","toLocation":"borrowed",
                  "timestamp":"2025-01-01T00:00:00Z","note":"legacy entry"}]
                """);
        Files.writeString(original.recordPath(Storage.NOTIFICATIONS), """
                [{"id":"n-1","recipientEmployeeId":"e-1","type":"REMINDER",
                  "folderNumber":"F-00001","message":"legacy reminder"}]
                """);
        Files.writeString(original.recordPath(Storage.REQUESTS), """
                [{"id":"r-1","folderNumber":"F-00001","requesterEmployeeId":"e-1",
                  "requesterName":"Legacy Requester","department":"Ward A",
                  "reserveOnReturn":false,"runner":"","reason":"",
                  "createdAt":"2025-01-01T00:00:00Z","updatedAt":"2025-01-01T00:00:00Z"}]
                """);

        Storage reopened = new Storage(dataDir);
        reopened.initialize();

        try (var backups = Files.list(dataDir.resolve("backups"))) {
            var files = backups.toList();
            assertTrue(files.stream().anyMatch(file -> file.getFileName().toString().endsWith("-folders.json")),
                    "Existing records should be backed up on startup.");
            Path backedUpFolders = files.stream()
                    .filter(file -> file.getFileName().toString().endsWith("-folders.json"))
                    .findFirst().orElseThrow();
            assertTrue(Files.readString(backedUpFolders).contains("F-00001"),
                    "The startup backup must snapshot the legacy folder content.");
        }

        PatientService patients = new PatientService(reopened);
        ShelfService shelves = new ShelfService(reopened);
        ArchiveService archive = new ArchiveService(reopened, patients, shelves);

        Patient patient = patients.findByNumber("P-00001").orElseThrow();
        assertEquals("Legacy Patient", patient.fullName());
        assertNull(patient.dateOfBirth());
        assertEquals("", patient.phone());
        assertEquals("", patient.notes());

        Shelf shelf = shelves.findByCode("A-01").orElseThrow();
        assertEquals(50, shelf.crampedAt());
        assertEquals(60, shelf.fullAt());

        FolderRecord folder = archive.findByNumber("F-00001").orElseThrow();
        assertEquals(FolderStatus.ON_SHELF, folder.status());
        assertFalse(folder.archived());
        assertEquals("", folder.borrower());
        assertEquals("", folder.slotLabel());
        assertNull(folder.missingSince());
        assertEquals("", folder.claimByEmployeeId());
        assertEquals("", folder.reservedForRequestId());
        assertNull(folder.reservedUntil());

        Transaction transaction = reopened.readList(Storage.TRANSACTIONS, Transaction.class).get(0);
        assertEquals("CHECKOUT", transaction.action());
        assertEquals("legacy entry", transaction.note());

        var notification = reopened.readList(Storage.NOTIFICATIONS,
                com.locaris.models.Notification.class).get(0);
        assertEquals("REMINDER", notification.type());
        assertNull(notification.createdAt());
        assertNull(notification.readAt());

        var request = reopened.readList(Storage.REQUESTS,
                com.locaris.models.FolderRequest.class).get(0);
        assertEquals("ROUTINE", request.priority().name());
        assertEquals("QUEUED", request.status().name());
    }
}
