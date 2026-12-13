package com.locaris.acceptance;

import com.locaris.core.DemoDataSeeder;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Shelf;
import com.locaris.models.LogEntry;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Proves the documented demo credentials can actually sign in. */
class DemoDataSeederAcceptanceTest {
    @TempDir
    Path dataDir;

    @Test
    void everyDemoAccountCanSignInAndDatasetStaysIdempotent() throws Exception {
        DemoDataSeeder.seed(dataDir);
        DemoDataSeeder.seed(dataDir); // must not duplicate records

        Storage storage = new Storage(dataDir);
        AuthenticationService auth = new AuthenticationService(storage);

        assertLogin(auth, "admin", "admin123", "Administrator", null);
        assertLogin(auth, "doctor", "doctor123", "Doctor", true);
        assertLogin(auth, "reception", "reception123", "Receptionist", true);
        assertLogin(auth, "records", "records123", "Records Officer", true);
        assertLogin(auth, "nurse1", "demo1234", "Nurse", true);
        assertLogin(auth, "clerk1", "demo1234", "Clerk", true);
        assertLogin(auth, "clerk", "clerk123", "Clerk", true);
        assertLogin(auth, "nurse", "nurse123", "Nurse", true);

        // Every seeded account (not just the first six) must sign in with
        // its documented password. Verified in parallel: 78 PBKDF2 checks
        // sequentially would dominate the suite for no extra signal.
        storage.readList(Storage.EMPLOYEES, Employee.class).parallelStream().forEach(employee -> {
            String password = switch (employee.username()) {
                case "admin" -> "admin123";
                case "doctor" -> "doctor123";
                case "reception" -> "reception123";
                case "records" -> "records123";
                case "clerk" -> "clerk123";
                case "nurse" -> "nurse123";
                default -> "demo1234";
            };
            try {
                assertTrue(auth.authenticate(employee.username(), password).isPresent(),
                        employee.username() + " should be able to sign in.");
            } catch (Exception e) {
                throw new AssertionError("Sign-in check failed for " + employee.username(), e);
            }
        });

        assertEquals(78, storage.readList(Storage.EMPLOYEES, Employee.class).size());
        assertEquals(12, storage.readList(Storage.SHELVES, Shelf.class).size());
        assertEquals(100, storage.readList(Storage.FOLDERS, FolderRecord.class).size());
        assertEquals(100, storage.readList(Storage.PATIENTS, com.locaris.models.Patient.class).size());
        assertEquals(6, storage.readList(Storage.REQUESTS, com.locaris.models.FolderRequest.class).size(),
                "Every 16th demo folder gets one seeded request (100 folders -> 6).");
    }

    /**
     * Regression test: a demo folder a user deliberately returned (or a
     * seeded archived folder they restored) must stay on the shelf when the
     * seeder reruns on the next demo launch — the removed "repair" branch
     * used to re-borrow/re-archive it and append a fresh log
     * entry every time.
     */
    @Test
    void userReturnedOrRestoredDemoFoldersStayOnShelfWhenSeederReruns() throws Exception {
        DemoDataSeeder.seed(dataDir);

        Storage storage = new Storage(dataDir);
        ArchiveService archive = new ArchiveService(storage, new PatientService(storage),
                new ShelfService(storage));
        CirculationService circulation = new CirculationService(storage, archive);

        FolderRecord borrowed = storage.readList(Storage.FOLDERS, FolderRecord.class).stream()
                .filter(folder -> !folder.archived() && folder.status() == FolderStatus.BORROWED)
                .findFirst().orElseThrow();
        FolderRecord archived = storage.readList(Storage.FOLDERS, FolderRecord.class).stream()
                .filter(FolderRecord::archived)
                .findFirst().orElseThrow();
        long checkoutsBefore = transactionCount(storage, borrowed.folderNumber(), "CHECKOUT");
        long archivesBefore = transactionCount(storage, archived.folderNumber(), "ARCHIVE");
        assertTrue(checkoutsBefore >= 1, "Seeded borrowed folder must start with a CHECKOUT logEntry.");
        assertTrue(archivesBefore >= 1, "Seeded archived folder must start with an ARCHIVE logEntry.");

        circulation.returnFolder(borrowed.folderNumber(), borrowed.borrower(), "admin");
        archive.restore(archived, "admin");

        DemoDataSeeder.seed(dataDir);

        Storage after = new Storage(dataDir);
        FolderRecord returned = folderByNumber(after, borrowed.folderNumber());
        assertEquals(FolderStatus.ON_SHELF, returned.status(),
                "A user-returned folder must not be re-borrowed by a reseed.");
        assertEquals(checkoutsBefore, transactionCount(after, borrowed.folderNumber(), "CHECKOUT"),
                "A reseed must not append a new CHECKOUT logEntry for a returned folder.");
        FolderRecord restored = folderByNumber(after, archived.folderNumber());
        assertFalse(restored.archived(), "A user-restored folder must not be re-archived by a reseed.");
        assertEquals(FolderStatus.ON_SHELF, restored.status());
        assertEquals(archivesBefore, transactionCount(after, archived.folderNumber(), "ARCHIVE"),
                "A reseed must not append a new ARCHIVE logEntry for a restored folder.");
    }

    private static FolderRecord folderByNumber(Storage storage, String folderNumber) throws Exception {
        return storage.readList(Storage.FOLDERS, FolderRecord.class).stream()
                .filter(folder -> folder.folderNumber().equalsIgnoreCase(folderNumber))
                .findFirst().orElseThrow();
    }

    private static long transactionCount(Storage storage, String folderNumber, String action) throws Exception {
        return storage.readList(Storage.LOGS, LogEntry.class).stream()
                .filter(logEntry -> logEntry.folderNumber().equalsIgnoreCase(folderNumber)
                        && action.equals(logEntry.action()))
                .count();
    }

    private static void assertLogin(AuthenticationService auth, String username, String password,
                                    String role, Boolean verified) throws Exception {
        Optional<Employee> employee = auth.authenticate(username, password);
        assertTrue(employee.isPresent(), username + " should be able to sign in.");
        assertEquals(role, employee.get().role());
        assertTrue(employee.get().active());
        if (verified != null) assertEquals(verified, employee.get().verified());
    }
}
