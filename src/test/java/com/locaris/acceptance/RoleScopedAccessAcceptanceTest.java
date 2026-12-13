package com.locaris.acceptance;

import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import com.locaris.models.DashboardStats;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.LogEntry;
import com.locaris.services.ArchiveService;
import com.locaris.services.AuthorizationService;
import com.locaris.services.CirculationService;
import com.locaris.services.DashboardService;
import com.locaris.services.MissingService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.RequestService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2 role-access coverage (D8–D10): the Capability table derived
 * from Roles, service-enforced Doctor/Nurse own-scope in circulation,
 * and actor-scoped reads (dashboard counts, request queue, missing
 * views, logs) for clinical roles.
 */
class RoleScopedAccessAcceptanceTest {
    @TempDir
    Path dataDir;

    private static final LocalDate PAST_DUE = LocalDate.of(2026, 1, 1);

    private record World(TestWorld base, Employee admin, Employee doctor, Employee otherDoctor,
                         Employee nurse, Employee clerk, Employee reception, Employee records,
                         ArchiveService archive, CirculationService circulation,
                         PolicyService policies, NotificationService notifications,
                         RequestService requests, DashboardService dashboard,
                         MissingService missing) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        Employee doctor = base.employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR,
                "H-2001", "Ward A", "Mon-Fri 08:00-17:00", "doctor123", "recover123");
        Employee otherDoctor = base.employees.create(admin, "dr.other", "Dr. Other", Roles.DOCTOR,
                "H-2002", "Ward B", "Mon-Fri 08:00-17:00", "doctor123", "recover123");
        Employee nurse = base.employees.create(admin, "nurse.one", "Nurse One", Roles.NURSE,
                "H-2003", "Ward A", "", "nurse1234", "recover123");
        Employee clerk = base.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                "H-2004", "Records", "", "clerk1234", "recover123");
        Employee reception = base.employees.create(admin, "front.desk", "Front Desk", Roles.RECEPTIONIST,
                "H-2005", "Reception", "", "reception123", "recover123");
        Employee records = base.employees.create(admin, "records", "Records Officer", Roles.RECORDS_OFFICER,
                "H-2006", "Records", "", "records123", "recover123");

        PatientService patients = new PatientService(base.storage);
        ShelfService shelves = new ShelfService(base.storage);
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", LocalDate.of(1980, 1, 1), "", "", admin.username());

        ArchiveService archive = new ArchiveService(base.storage, patients, shelves);
        CirculationService circulation = new CirculationService(base.storage, archive);
        PolicyService policies = new PolicyService(base.storage, base.clock);
        NotificationService notifications = new NotificationService(base.storage, base.clock);
        RequestService requests = new RequestService(base.storage, archive, policies, notifications,
                base.clock);
        circulation.setRequestHook(requests);
        DashboardService dashboard = new DashboardService(base.storage, shelves, policies, archive,
                base.clock);
        MissingService missing = new MissingService(base.storage, archive, notifications, policies,
                base.clock);
        return new World(base, admin, doctor, otherDoctor, nurse, clerk, reception, records,
                archive, circulation, policies, notifications, requests, dashboard, missing);
    }

    private FolderRecord folder(World world, String number) throws Exception {
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        return world.archive().create(patient.id(), number, "A-01", world.admin().username());
    }

    private static Employee employee(String role, boolean verified, boolean active) {
        return new Employee("id-" + role, "user", "Display", role, "H-1", "Ward A", "Mon-Fri",
                verified, "admin", Instant.EPOCH, "hash", "rehash", Instant.EPOCH, active);
    }

    @Test
    void capabilityTableMatchesRolesPredicates() {
        assertEquals(Set.of(Capability.values()), Capability.of(employee(Roles.ADMIN, true, true)),
                "Administrator holds every capability");

        Set<Capability> officer = Capability.of(employee(Roles.RECORDS_OFFICER, true, true));
        assertFalse(officer.contains(Capability.MANAGE_EMPLOYEES));
        assertFalse(officer.contains(Capability.SECURITY_POLICIES));
        assertFalse(officer.contains(Capability.REQUEST_FOR_OTHERS));
        assertTrue(officer.contains(Capability.ARCHIVE));
        assertTrue(officer.contains(Capability.OPERATIONAL_POLICIES));
        assertTrue(officer.contains(Capability.RELEASE_HOLD));
        assertTrue(officer.contains(Capability.MARK_FOUND));
        assertTrue(officer.contains(Capability.VIEW_SYNC_STATUS));

        Set<Capability> clerk = Capability.of(employee(Roles.CLERK, true, true));
        assertTrue(clerk.contains(Capability.MANAGE_FOLDERS));
        assertTrue(clerk.contains(Capability.HANDLE_MISSING));
        assertTrue(clerk.contains(Capability.WORK_QUEUE));
        assertFalse(clerk.contains(Capability.MARK_FOUND), "Clerk may not mark found (canMarkFound)");
        assertFalse(clerk.contains(Capability.ARCHIVE));
        assertFalse(clerk.contains(Capability.OPERATIONAL_POLICIES));
        assertFalse(clerk.contains(Capability.RELEASE_HOLD));
        assertFalse(clerk.contains(Capability.REQUEST_FOR_OTHERS));

        Set<Capability> doctor = Capability.of(employee(Roles.DOCTOR, true, true));
        assertTrue(doctor.contains(Capability.CHECKOUT));
        assertTrue(doctor.contains(Capability.REQUEST_SELF));
        assertEquals(Set.of(Capability.CHECKOUT, Capability.REQUEST_SELF), doctor);

        Set<Capability> unverifiedDoctor = Capability.of(employee(Roles.DOCTOR, false, true));
        assertFalse(unverifiedDoctor.contains(Capability.CHECKOUT),
                "Unverified clinical staff may queue but not borrow");
        assertTrue(unverifiedDoctor.contains(Capability.REQUEST_SELF));

        Set<Capability> reception = Capability.of(employee(Roles.RECEPTIONIST, true, true));
        assertTrue(reception.contains(Capability.REQUEST_FOR_OTHERS));
        assertTrue(reception.contains(Capability.MARK_FOUND));
        assertTrue(reception.contains(Capability.WORK_QUEUE));
        assertFalse(reception.contains(Capability.MANAGE_FOLDERS));
        assertFalse(reception.contains(Capability.RELEASE_HOLD));

        assertFalse(Capability.CHECKOUT.allows(employee(Roles.ADMIN, true, false)),
                "Inactive accounts hold no custody capability");
        assertEquals(Set.of(), Capability.of(null));
    }

    @Test
    void policyFieldGroupsDefaultToSecurityOnlyForUnknownKeys() {
        for (String key : List.of("awaitingConfirmationDays", "missingAfterDays", "claimValidityDays",
                "archiveInactiveMonths", "reservationHoldHours", "reminderCooldownHours",
                "defaultCrampedAt", "defaultFullAt", "loanDays")) {
            assertEquals(PolicyService.PolicyGroup.OPERATIONAL, PolicyService.groupOf(key), key);
        }
        assertEquals(PolicyService.PolicyGroup.SECURITY, PolicyService.groupOf("someFutureSecurityKey"));
    }

    @Test
    void clinicalOwnScopeIsEnforcedInCirculation() throws Exception {
        World world = world();
        folder(world, "F-1");
        folder(world, "F-2");
        folder(world, "F-3");

        // Doctor may not check out to someone else; to self is fine.
        assertThrows(SecurityException.class, () -> world.circulation().checkout(
                "F-1", world.otherDoctor().displayName(), "Ward A", "",
                LocalDate.of(2026, 1, 12), world.doctor().username()));
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "",
                LocalDate.of(2026, 1, 12), world.doctor().username());

        // Records staff may check out on behalf; the clinical holder then
        // may not return/transfer another clinician's borrow.
        world.circulation().checkout("F-2", world.otherDoctor().displayName(), "Ward B", "",
                LocalDate.of(2026, 1, 12), world.admin().username());
        assertThrows(SecurityException.class, () -> world.circulation().returnFolder(
                "F-2", world.doctor().displayName(), world.doctor().username()));
        assertThrows(SecurityException.class, () -> world.circulation().transfer(
                "F-2", "Ward B", "Ward C", "", world.doctor().username()));

        // Own return works; nurse has the same own-scope both ways.
        world.circulation().returnFolder("F-1", world.doctor().displayName(),
                world.doctor().username());
        assertThrows(SecurityException.class, () -> world.circulation().checkout(
                "F-3", world.doctor().displayName(), "Ward A", "",
                LocalDate.of(2026, 1, 12), world.nurse().username()));
        world.circulation().checkout("F-3", world.nurse().displayName(), "Ward A", "",
                LocalDate.of(2026, 1, 12), world.nurse().username());
    }

    @Test
    void scopedReadsLimitClinicalRolesToOwnRows() throws Exception {
        World world = world();
        folder(world, "F-1");
        folder(world, "F-2");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "",
                PAST_DUE, world.admin().username());
        world.circulation().checkout("F-2", world.otherDoctor().displayName(), "Ward B", "",
                PAST_DUE, world.admin().username());
        FolderRequest own = world.requests().create(world.doctor(), "F-2", "", "Routine",
                true, "", "");
        FolderRequest reception = world.requests().create(world.reception(), "F-1",
                world.reception().id(), "Routine", false, "", "");

        DashboardStats doctorStats = world.dashboard().statsFor(world.doctor());
        assertEquals(1, doctorStats.borrowed());
        assertEquals(1, doctorStats.overdue());
        assertEquals(1, doctorStats.awaitingConfirmation());
        assertEquals(0, doctorStats.patients());
        assertEquals(0, doctorStats.archiveCandidates());
        assertEquals(2, world.dashboard().statsFor(world.admin()).borrowed());

        List<FolderRequest> doctorQueue = world.requests().queueFor(world.doctor());
        assertEquals(List.of(own.id()), doctorQueue.stream().map(FolderRequest::id).toList());
        assertTrue(world.requests().queueFor(world.reception()).stream()
                .map(FolderRequest::id).toList().containsAll(List.of(own.id(), reception.id())));
        assertTrue(world.requests().queueFor(world.clerk()).stream()
                .map(FolderRequest::id).toList().containsAll(List.of(own.id(), reception.id())),
                "Queue workers (clerk) see the full queue");

        List<LogEntry> doctorLogs = world.circulation().logEntriesFor(world.doctor());
        assertTrue(doctorLogs.stream().allMatch(entry ->
                world.doctor().username().equalsIgnoreCase(entry.actor())
                        || AuthorizationService.matchesEmployee(entry.borrower(), world.doctor())
                        || AuthorizationService.matchesEmployee(entry.runner(), world.doctor())));
        assertTrue(doctorLogs.stream().anyMatch(entry -> "REQUEST_CREATED".equals(entry.action())
                && "F-2".equals(entry.folderNumber())));
        assertTrue(doctorLogs.stream().noneMatch(entry -> "CHECKOUT".equals(entry.action())
                && "F-2".equals(entry.folderNumber())));
        assertTrue(world.circulation().logEntriesFor(world.admin()).stream()
                .anyMatch(entry -> "CHECKOUT".equals(entry.action())
                        && "F-2".equals(entry.folderNumber())));

        List<MissingService.MissingView> doctorViews = world.missing().viewsFor(world.doctor());
        assertEquals(List.of("F-1"), doctorViews.stream()
                .map(view -> view.folder().folderNumber()).toList());
        assertEquals(2, world.missing().viewsFor(world.clerk()).size());
    }
}
