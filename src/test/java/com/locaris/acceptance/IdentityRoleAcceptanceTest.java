package com.locaris.acceptance;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

            IllegalArgumentException blocked = assertThrows(IllegalArgumentException.class,
                    () -> world.employees.requireEligibleToBorrow(pendingDoctor));
            assertTrue(blocked.getMessage().contains("not verified"));

            Employee verified = world.employees.verify(admin, pendingDoctor.id(), "H-6001",
                    "Ward C", "Mon-Fri 09:00-18:00");
            assertTrue(verified.verified());
            world.employees.requireEligibleToBorrow(verified);

            Employee pendingClerk = world.signUp("clerk.pending", "Clerk Pending", Roles.CLERK,
                    "clerk1234", "recover123");
            assertFalse(pendingClerk.verified());
            world.employees.requireEligibleToBorrow(pendingClerk);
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
}
