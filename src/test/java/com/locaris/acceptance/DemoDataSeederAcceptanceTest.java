package com.locaris.acceptance;

import com.locaris.core.DemoDataSeeder;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.Shelf;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

        // Every seeded account (not just the first six) must sign in with
        // its documented password. Verified in parallel: 600 PBKDF2 checks
        // sequentially would dominate the suite for no extra signal.
        storage.readList(Storage.EMPLOYEES, Employee.class).parallelStream().forEach(employee -> {
            String password = switch (employee.username()) {
                case "admin" -> "admin123";
                case "doctor" -> "doctor123";
                case "reception" -> "reception123";
                case "records" -> "records123";
                default -> "demo1234";
            };
            try {
                assertTrue(auth.authenticate(employee.username(), password).isPresent(),
                        employee.username() + " should be able to sign in.");
            } catch (Exception e) {
                throw new AssertionError("Sign-in check failed for " + employee.username(), e);
            }
        });

        assertEquals(600, storage.readList(Storage.EMPLOYEES, Employee.class).size());
        assertEquals(12, storage.readList(Storage.SHELVES, Shelf.class).size());
        assertEquals(16000, storage.readList(Storage.FOLDERS, FolderRecord.class).size());
        assertEquals(16000, storage.readList(Storage.PATIENTS, com.locaris.models.Patient.class).size());
        assertEquals(1000, storage.readList(Storage.REQUESTS, com.locaris.models.FolderRequest.class).size(),
                "Every 16th demo folder gets one seeded request.");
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
