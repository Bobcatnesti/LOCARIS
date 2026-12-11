package com.locaris.acceptance;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.auth.PasswordService;
import com.locaris.storage.RecordStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityRoleAcceptanceTest {
    @TempDir
    Path dataDir;

    @Test
    void adminCreatesVerifiedDoctorWithHospitalIdAndSchedule() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee doctor = world.employees.create(admin, "dr.cruz", "Dr. Cruz", Roles.DOCTOR,
                    "H-1001", "Ward A", "Mon-Fri 08:00-17:00", "doctor123", "recover123");

            assertEquals(Roles.DOCTOR, doctor.role());
            assertEquals("H-1001", doctor.hospitalId());
            assertEquals("Ward A", doctor.department());
            assertEquals("Mon-Fri 08:00-17:00", doctor.schedule());
            assertTrue(doctor.verified());
            assertEquals(admin.username(), doctor.verifiedBy());
            assertNotNull(doctor.verifiedAt());

            assertTrue(world.authentication.authenticate("dr.cruz", "doctor123").isPresent());
            assertEquals(doctor.id(), world.employees.findByHospitalId("h-1001").orElseThrow().id());
        }
    }

    @Test
    void duplicateHospitalIdIsRejectedCaseInsensitively() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            world.employees.create(admin, "dr.one", "Dr. One", Roles.DOCTOR, "H-2001",
                    "", "Mon-Fri", "doctor123", "recover123");

            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> world.employees.create(admin, "dr.two", "Dr. Two", Roles.DOCTOR, "h-2001",
                            "", "Mon-Fri", "doctor123", "recover123"));
            assertTrue(error.getMessage().contains("already assigned"));
            assertTrue(world.employees.findByUsername("dr.two").isEmpty(),
                    "A rejected duplicate must not be persisted.");
        }
    }

    @Test
    void doctorScheduleIsRequiredButOptionalForOtherRoles() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();

            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> world.employees.create(admin, "dr.noschedule", "Dr. No Schedule",
                            Roles.DOCTOR, "H-3001", "", "   ", "doctor123", "recover123"));
            assertTrue(error.getMessage().contains("schedule is required"));

            Employee nurse = world.employees.create(admin, "nurse.one", "Nurse One", Roles.NURSE,
                    "H-3002", "Ward B", "", "nurse1234", "recover123");
            assertEquals("", nurse.schedule());
            assertEquals(Roles.NURSE, nurse.role());
        }
    }

    @Test
    void invalidRoleIsRejected() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            assertThrows(IllegalArgumentException.class,
                    () -> world.employees.create(admin, "someone", "Someone", "Wizard",
                            "H-4001", "", "", "password123", "recover123"));
            assertTrue(world.employees.findByUsername("someone").isEmpty(),
                    "An invalid-role account must not be persisted.");
        }
    }

    @Test
    void nonAdminCannotCreateOrEditEmployees() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee clerk = world.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                    "H-5001", "Front desk", "", "clerk1234", "recover123");

            assertThrows(SecurityException.class,
                    () -> world.employees.create(clerk, "dr.bad", "Dr. Bad", Roles.DOCTOR,
                            "H-5002", "", "Mon-Fri", "doctor123", "recover123"));
            assertThrows(SecurityException.class,
                    () -> world.employees.update(clerk, clerk.id(), "Changed", Roles.CLERK,
                            "H-5001", "Front desk", "", true));
            assertTrue(world.employees.findByUsername("dr.bad").isEmpty(),
                    "A non-admin create must not be persisted.");
            assertEquals("Clerk One", world.employees.findById(clerk.id()).orElseThrow().displayName(),
                    "A non-admin edit must not change the stored record.");
        }
    }

    @Test
    void unverifiedClinicalAccountIsBlockedUntilAdminVerifiesIt() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee pendingDoctor = world.signUp("dr.pending", "Dr. Pending", Roles.DOCTOR,
                    "doctor123", "recover123");
            assertFalse(pendingDoctor.verified());
            assertFalse(pendingDoctor.active(),
                    "Self-registered accounts stay pending (inactive) until an admin activates them.");

            IllegalArgumentException pendingBlocked = assertThrows(IllegalArgumentException.class,
                    () -> world.employees.requireEligibleToBorrow(pendingDoctor));
            assertTrue(pendingBlocked.getMessage().contains("inactive"));

            // Activation alone lets the account sign in, but it is not
            // verification: clinical borrowing still needs the hospital ID.
            Employee activated = world.employees.setActive(admin, pendingDoctor.id(), true);
            assertTrue(activated.active());
            assertFalse(activated.verified());

            IllegalArgumentException blocked = assertThrows(IllegalArgumentException.class,
                    () -> world.employees.requireEligibleToBorrow(activated));
            assertTrue(blocked.getMessage().contains("not verified"));

            Employee verified = world.employees.verify(admin, pendingDoctor.id(), "H-6001",
                    "Ward C", "Mon-Fri 09:00-18:00");
            assertTrue(verified.verified());
            assertTrue(verified.active(), "Verification must preserve the activated state.");
            world.employees.requireEligibleToBorrow(verified);

            Employee pendingClerk = world.signUp("clerk.pending", "Clerk Pending", Roles.CLERK,
                    "clerk1234", "recover123");
            assertFalse(pendingClerk.verified());
            assertFalse(pendingClerk.active());
            assertThrows(IllegalArgumentException.class,
                    () -> world.employees.requireEligibleToBorrow(pendingClerk),
                    "A pending clerk account must not borrow before admin activation.");

            Employee activeClerk = world.employees.setActive(admin, pendingClerk.id(), true);
            assertFalse(activeClerk.verified(),
                    "Clerk activation must not fabricate verification.");
            world.employees.requireEligibleToBorrow(activeClerk);
        }
    }

    @Test
    void selfRegisteredAccountCannotSignInUntilAdminActivatesIt() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee pending = world.signUp("front.clerk", "Front Clerk", Roles.CLERK,
                    "clerk1234", "recover123");

            assertFalse(pending.active());
            assertFalse(world.employees.findByUsername("front.clerk").orElseThrow().active(),
                    "The persisted self-registered record must start inactive.");
            assertTrue(world.authentication.authenticate("front.clerk", "clerk1234").isEmpty(),
                    "A pending account must not sign in with the correct password.");

            Employee activated = world.employees.setActive(admin, pending.id(), true);
            assertTrue(activated.active());
            assertTrue(world.authentication.authenticate("front.clerk", "clerk1234").isPresent(),
                    "Admin activation from the Employees flow must enable sign-in.");
            assertTrue(world.authentication.authenticate("front.clerk", "wrong-password").isEmpty());
        }
    }

    @Test
    void recoveryRunsDummyVerifyForUnknownAndInactiveAccounts() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            CountingPasswords passwords = new CountingPasswords();
            AuthenticationService auth = new AuthenticationService(world.storage, passwords);
            Employee pending = auth.register("pending.user", "Pending User", Roles.CLERK,
                    "password123", "recovery123");
            passwords.reset();

            IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                    () -> auth.recover("no.such.user", "recovery123", "newpassword1", "newrecovery1"));
            assertEquals(1, passwords.verifyCalls,
                    "Unknown-username recovery must still run one PBKDF2 verify (timing oracle).");
            assertTrue(passwords.lastEncoded.startsWith("pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA==$"),
                    "Unknown-username recovery must verify against the dummy hash: "
                            + passwords.lastEncoded);
            assertNotEquals(pending.recoveryHash(), passwords.lastEncoded);

            IllegalArgumentException inactive = assertThrows(IllegalArgumentException.class,
                    () -> auth.recover("pending.user", "recovery123", "newpassword1", "newrecovery1"),
                    "Even the correct recovery code must not recover a pending account.");
            assertEquals(unknown.getMessage(), inactive.getMessage());
            assertEquals(2, passwords.verifyCalls,
                    "Inactive-account recovery must also run one PBKDF2 verify.");
            assertTrue(passwords.lastEncoded.startsWith("pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA==$"),
                    "Inactive-account recovery must verify against the dummy hash, not the real one.");
            assertNotEquals(pending.recoveryHash(), passwords.lastEncoded);

            world.employees.setActive(admin, pending.id(), true);
            passwords.reset();
            IllegalArgumentException wrongCode = assertThrows(IllegalArgumentException.class,
                    () -> auth.recover("pending.user", "wrong-recovery", "newpassword1", "newrecovery1"));
            assertEquals(unknown.getMessage(), wrongCode.getMessage());
            assertEquals(1, passwords.verifyCalls);
            assertEquals(pending.recoveryHash(), passwords.lastEncoded,
                    "An active account with a wrong code verifies against its real recovery hash.");

            assertTrue(auth.authenticate("pending.user", "password123").isPresent(),
                    "Failed recovery attempts must not change the password.");
        }
    }

    @Test
    void auditAppendFailureIsLoggedAndDoesNotFailRegistration() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            AuthenticationService auth = new AuthenticationService(new FailingAuditStore(world.storage));
            Path logPath = dataDir.resolve("audit-failure.log");
            Logs.initialize(logPath);
            Employee registered;
            try {
                registered = auth.register("audit.user", "Audit User", Roles.CLERK,
                        "password123", "recovery123");
            } finally {
                Logs.close();
            }

            assertFalse(registered.active());
            assertTrue(world.employees.findByUsername("audit.user").isPresent(),
                    "The account change must persist even when the audit append fails.");
            String log = Files.readString(logPath);
            assertTrue(log.contains("Failed to append audit event for ACCOUNT_REGISTERED (audit.user)"),
                    "A lost audit append must be logged, not swallowed: " + log);
        }
    }

    @Test
    void inactiveAccountCannotBorrow() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee doctor = world.employees.create(admin, "dr.leave", "Dr. Leave", Roles.DOCTOR,
                    "H-7001", "", "Mon-Fri", "doctor123", "recover123");

            Employee inactive = world.employees.setActive(admin, doctor.id(), false);
            assertFalse(inactive.active());
            assertThrows(IllegalArgumentException.class,
                    () -> world.employees.requireEligibleToBorrow(inactive));
        }
    }

    @Test
    void selfRegistrationCannotClaimPrivilegedOrUnknownRoles() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            world.bootstrapAdmin();

            assertThrows(SecurityException.class,
                    () -> world.signUp("evil.admin", "Evil", Roles.ADMIN, "evil12345", "recover123"));
            assertThrows(SecurityException.class,
                    () -> world.signUp("evil.records", "Evil", Roles.RECORDS_OFFICER, "evil12345", "recover123"));
            assertThrows(IllegalArgumentException.class,
                    () -> world.signUp("garbage.user", "Garbage", "banana", "garbage123", "recover123"));

            assertTrue(world.employees.findByUsername("evil.admin").isEmpty());
            assertTrue(world.employees.findByUsername("evil.records").isEmpty());
            assertTrue(world.employees.findByUsername("garbage.user").isEmpty());
        }
    }

    @Test
    void lastAdminCannotBeDemotedOrDeactivated() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();

            // Demoting the sole administrator (even oneself, still active)
            // must be refused: it would leave no active administrator.
            assertThrows(IllegalArgumentException.class,
                    () -> world.employees.update(admin, admin.id(), "Records Administrator", Roles.CLERK,
                            admin.hospitalId(), "Records", "", true));
            assertEquals(Roles.ADMIN, world.employees.findByUsername("admin").orElseThrow().role());
            assertThrows(IllegalArgumentException.class,
                    () -> world.employees.setActive(admin, admin.id(), false));
            assertTrue(world.employees.findByUsername("admin").orElseThrow().active(),
                    "The sole administrator must stay active when deactivation is refused.");

            // With a second active administrator, demotion is allowed.
            Employee second = world.employees.create(admin, "admin.two", "Admin Two",
                    Roles.ADMIN, "H-8101", "", "", "admin21234", "recover123");
            Employee demoted = world.employees.update(admin, admin.id(), "Records Administrator",
                    Roles.CLERK, "ADMIN-0001", "Records", "", true);
            assertEquals(Roles.CLERK, demoted.role());
            assertEquals(Roles.ADMIN, world.employees.findByUsername("admin.two").orElseThrow().role());
        }
    }

    @Test
    void demotedOrDeactivatedAdminSnapshotLosesManagementRights() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee secondAdmin = world.employees.create(admin, "admin.two", "Admin Two",
                    Roles.ADMIN, "H-8001", "", "", "admin21234", "recover123");

            // Demote in storage; the stale login-time snapshot still says Admin.
            world.employees.update(admin, secondAdmin.id(), "Admin Two", Roles.CLERK,
                    "H-8001", "", "", true);
            assertThrows(SecurityException.class,
                    () -> world.employees.create(secondAdmin, "dr.bad3", "Dr. Bad", Roles.DOCTOR,
                            "H-8002", "", "Mon-Fri", "doctor123", "recover123"));

            // Deactivation also revokes rights for a stale snapshot.
            Employee thirdAdmin = world.employees.create(admin, "admin.three", "Admin Three",
                    Roles.ADMIN, "H-8003", "", "", "admin31234", "recover123");
            world.employees.setActive(admin, thirdAdmin.id(), false);
            assertThrows(SecurityException.class,
                    () -> world.employees.create(thirdAdmin, "dr.bad4", "Dr. Bad", Roles.DOCTOR,
                            "H-8004", "", "Mon-Fri", "doctor123", "recover123"));
        }
    }

    @Test
    void bootstrapCreatesAdminWhenFirstRecordIsNotAdmin() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            String legacyClerk = """
                    [{
                      "id": "legacy-clerk",
                      "username": "old.clerk",
                      "displayName": "Old Clerk",
                      "role": "Clerk",
                      "passwordHash": "unused",
                      "recoveryHash": "unused",
                      "createdAt": "2025-01-01T00:00:00Z",
                      "active": true
                    }]
                    """;
            Files.writeString(world.storage.recordPath(Storage.EMPLOYEES), legacyClerk);

            Employee admin = world.employees.ensureBootstrapAdmin("admin", "Records Administrator",
                    "admin123", "LOCARIS1");

            assertEquals(Roles.ADMIN, admin.role());
            assertEquals(2, world.employees.list().size());
            assertTrue(world.employees.findByUsername("admin").isPresent());
            assertTrue(world.employees.findByUsername("old.clerk").isPresent());
        }
    }

    @Test
    void bootstrapFailsClearlyWhenAdminUsernameTakenByNonAdmin() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            String legacyClerk = """
                    [{
                      "id": "legacy-adminname",
                      "username": "admin",
                      "displayName": "Not An Admin",
                      "role": "Clerk",
                      "passwordHash": "unused",
                      "recoveryHash": "unused",
                      "createdAt": "2025-01-01T00:00:00Z",
                      "active": true
                    }]
                    """;
            Files.writeString(world.storage.recordPath(Storage.EMPLOYEES), legacyClerk);

            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> world.employees.ensureBootstrapAdmin("admin", "Records Administrator",
                            "admin123", "LOCARIS1"));
            assertTrue(error.getMessage().contains("not an administrator"), error.getMessage());
        }
    }

    @Test
    void legacyEmployeeRecordLoadsWithSafeDefaults() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            String legacy = """
                    [{
                      "id": "legacy-1",
                      "username": "old.clerk",
                      "displayName": "Old Clerk",
                      "role": "Clerk",
                      "passwordHash": "unused",
                      "recoveryHash": "unused",
                      "createdAt": "2025-01-01T00:00:00Z",
                      "active": true
                    }]
                    """;
            Files.writeString(world.storage.recordPath(Storage.EMPLOYEES), legacy);

            Employee employee = world.employees.list().get(0);
            assertEquals("old.clerk", employee.username());
            assertEquals("", employee.hospitalId());
            assertEquals("", employee.department());
            assertEquals("", employee.schedule());
            assertFalse(employee.verified());
            assertTrue(employee.active());
        }
    }

    /** PasswordService spy recording verify inputs, to prove dummy-hash timing cover. */
    private static final class CountingPasswords extends PasswordService {
        int verifyCalls;
        String lastEncoded;

        @Override
        public boolean verify(String password, String encoded) {
            verifyCalls++;
            lastEncoded = encoded;
            return super.verify(password, encoded);
        }

        void reset() {
            verifyCalls = 0;
            lastEncoded = null;
        }
    }

    /** Delegating store whose audit append always fails, for auditQuietly coverage. */
    private static final class FailingAuditStore implements RecordStore {
        private final RecordStore delegate;

        FailingAuditStore(RecordStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> List<T> readList(String filename, Class<T> type) throws IOException {
            return delegate.readList(filename, type);
        }

        @Override
        public <T> void writeList(String filename, List<T> records) throws IOException {
            delegate.writeList(filename, records);
        }

        @Override
        public void appendEvent(Map<String, String> event) throws IOException {
            throw new IOException("audit unavailable");
        }

        @Override
        public String recordStamp(String filename) {
            return delegate.recordStamp(filename);
        }
    }
}
