package com.locaris.acceptance;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceAuthorizationAcceptanceTest {
    @TempDir
    Path dataDir;

    @Test
    void catalogChangesRequireAStaffRoleThatManagesFolders() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee clerk = world.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                    "H-1001", "Front desk", "", "clerk1234", "recover123");
            Employee doctor = world.employees.create(admin, "dr.one", "Dr. One", Roles.DOCTOR,
                    "H-1002", "Ward A", "Mon-Fri", "doctor123", "recover123");

            PatientService patients = new PatientService(world.storage);
            ShelfService shelves = new ShelfService(world.storage);
            ArchiveService archive = new ArchiveService(world.storage, patients, shelves);

            shelves.create("A-01", 50, 60, clerk.username());
            patients.create("P-00001", "Patient One", LocalDate.of(1990, 1, 1), "", "", clerk.username());

            assertThrows(SecurityException.class,
                    () -> patients.create("P-00002", "Patient Two", null, "", "", doctor.username()));
            assertThrows(SecurityException.class,
                    () -> shelves.create("B-01", 50, 60, doctor.username()));
            assertThrows(SecurityException.class,
                    () -> archive.create(patients.findByNumber("P-00001").orElseThrow().id(),
                            "F-00002", "A-01", doctor.username()));
            assertTrue(patients.findByNumber("P-00002").isEmpty(),
                    "A doctor-created patient must not be persisted.");
            assertTrue(shelves.findByCode("B-01").isEmpty(),
                    "A doctor-created shelf must not be persisted.");
            assertTrue(archive.findByNumber("F-00002").isEmpty(),
                    "A doctor-created folder must not be persisted.");
        }
    }

    @Test
    void verifiedDoctorCanCheckoutButUnverifiedClinicalAccountCannot() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee doctor = world.employees.create(admin, "dr.verified", "Dr. Verified", Roles.DOCTOR,
                    "H-2001", "Ward A", "Mon-Fri", "doctor123", "recover123");
            Employee pending = world.signUp("dr.pending", "Dr. Pending", Roles.DOCTOR,
                    "doctor123", "recover123");

            PatientService patients = new PatientService(world.storage);
            ShelfService shelves = new ShelfService(world.storage);
            ArchiveService archive = new ArchiveService(world.storage, patients, shelves);
            CirculationService circulation = new CirculationService(world.storage, archive);

            shelves.create("A-01", 50, 60, admin.username());
            var patient = patients.create("P-00001", "Patient One", null, "", "", admin.username());
            archive.create(patient.id(), "F-00001", "A-01", admin.username());

            FolderRecord checkedOut = circulation.checkout("F-00001", "Dr. Verified", "Ward A",
                    "Dr. Verified", LocalDate.now().plusDays(3), doctor.username());
            assertEquals("Dr. Verified", checkedOut.borrower());

            circulation.returnFolder("F-00001", "Dr. Verified", doctor.username());
            assertThrows(SecurityException.class,
                    () -> circulation.checkout("F-00001", "Dr. Pending", "Ward A", "",
                            LocalDate.now().plusDays(3), pending.username()));
        }
    }

    @Test
    void receptionistCanHandleMissingButNotArchive() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee receptionist = world.employees.create(admin, "front.desk", "Front Desk",
                    Roles.RECEPTIONIST, "H-3001", "Reception", "", "reception123", "recover123");
            Employee clerk = world.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                    "H-3002", "Front desk", "", "clerk1234", "recover123");

            PatientService patients = new PatientService(world.storage);
            ShelfService shelves = new ShelfService(world.storage);
            ArchiveService archive = new ArchiveService(world.storage, patients, shelves);
            CirculationService circulation = new CirculationService(world.storage, archive);

            shelves.create("A-01", 50, 60, admin.username());
            var patient = patients.create("P-00001", "Patient One", null, "", "", admin.username());
            archive.create(patient.id(), "F-00001", "A-01", admin.username());

            circulation.checkout("F-00001", "Dr. One", "Ward A", "", LocalDate.now().plusDays(3), admin.username());
            circulation.returnFolder("F-00001", "Dr. One", admin.username());
            circulation.markMissing("F-00001", receptionist.username());

            FolderRecord shelfFolder = archive.create(patient.id(), "F-00002", "A-01", admin.username());
            assertThrows(SecurityException.class,
                    () -> archive.archive(shelfFolder, receptionist.username()));
            assertThrows(SecurityException.class,
                    () -> archive.archive(shelfFolder, clerk.username()));

            FolderRecord archived = archive.archive(shelfFolder, admin.username());
            assertEquals(true, archived.archived());
        }
    }
}
