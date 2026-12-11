package com.locaris.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.RequestService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.locaris.modules.Storage;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 6 acceptance coverage: the configurable six-month inactivity rule,
 * exclusion of borrowed/missing/reserved folders, Records Officer batch
 * approval with audit, and manual restore.
 */
class ArchivePolicyAcceptanceTest {
    @TempDir
    Path dataDir;

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 5);

    private record World(TestWorld base, Employee admin, Employee records, Employee clerk,
                         ArchiveService archive, CirculationService circulation,
                         PolicyService policies, RequestService requests) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        Employee records = base.employees.create(admin, "records", "Records Officer", Roles.RECORDS_OFFICER,
                "H-2001", "Records", "", "records123", "recover123");
        Employee clerk = base.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                "H-2002", "Records", "", "clerk1234", "recover123");
        PatientService patients = new PatientService(base.storage);
        ShelfService shelves = new ShelfService(base.storage);
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Archive Patient", LocalDate.of(1980, 1, 1), "", "",
                admin.username());
        PolicyService policies = new PolicyService(base.storage, base.clock);
        ArchiveService archive = new ArchiveService(base.storage, patients, shelves, base.clock, policies);
        CirculationService circulation = new CirculationService(base.storage, archive);
        RequestService requests = new RequestService(base.storage, archive, policies,
                new com.locaris.services.NotificationService(base.storage, base.clock), base.clock);
        circulation.setRequestHook(requests);
        return new World(base, admin, records, clerk, archive, circulation, policies, requests);
    }

    private FolderRecord folder(World world, String number) throws Exception {
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        return world.archive().create(patient.id(), number, "A-01", world.admin().username());
    }

    /** Fixture setup only: writes the folder state directly to storage. */
    private void replaceFolder(World world, FolderRecord updated) throws Exception {
        List<FolderRecord> folders = new ArrayList<>(
                world.base().storage.readList(Storage.FOLDERS, FolderRecord.class));
        for (int i = 0; i < folders.size(); i++) {
            if (folders.get(i).id().equals(updated.id())) {
                folders.set(i, updated);
                break;
            }
        }
        world.base().storage.writeList(Storage.FOLDERS, folders);
    }

    private FolderRecord withActivity(World world, FolderRecord folder, LocalDate lastActivity)
            throws Exception {
        FolderRecord updated = folder.withState(folder.archived(), folder.archiveBox(), folder.status(),
                folder.borrower(), folder.department(), folder.runner(), folder.dueDate(), lastActivity);
        replaceFolder(world, updated);
        return updated;
    }

    @Test
    void sixMonthBoundaryIsInclusiveAndRecentFoldersAreExcluded() throws Exception {
        World world = world();
        FolderRecord boundary = folder(world, "F-BOUNDARY");
        FolderRecord recent = folder(world, "F-RECENT");
        withActivity(world, boundary, TODAY.minusMonths(6));
        withActivity(world, recent, TODAY.minusMonths(6).plusDays(1));

        List<FolderRecord> candidates = world.archive().candidates();

        assertEquals(List.of(boundary.id()), candidates.stream().map(FolderRecord::id).toList(),
                "Exactly six inactive months qualifies; one day less does not.");
    }

    @Test
    void borrowedMissingReservedAndArchivedFoldersAreNeverCandidates() throws Exception {
        World world = world();
        FolderRecord borrowed = folder(world, "F-BORROWED");
        FolderRecord missing = folder(world, "F-MISSING");
        FolderRecord reserved = folder(world, "F-RESERVED");
        FolderRecord archived = folder(world, "F-ARCHIVED");
        LocalDate old = TODAY.minusMonths(9);

        borrowed = borrowed.withState(false, "", FolderStatus.BORROWED,
                "Dr. Holder", "Ward A", "", TODAY.minusDays(1), old);
        replaceFolder(world, borrowed);
        missing = missing.withState(false, "", FolderStatus.MISSING,
                "", "", "", null, old).withMissingSince(TODAY.minusDays(10));
        replaceFolder(world, missing);
        reserved = reserved.withReservation("req-1",
                world.base().clock.instant().plusSeconds(3600));
        replaceFolder(world, reserved);
        reserved = withActivity(world, reserved, old);
        archived = archived.withState(true, "ARC-01", FolderStatus.ON_SHELF,
                "", "", "", null, old);
        replaceFolder(world, archived);

        assertTrue(world.archive().candidates().isEmpty(),
                "Only idle on-shelf folders without a live hold may be archived.");
        assertFalse(world.archive().isCandidate(borrowed, world.base().clock.instant()));
        assertFalse(world.archive().isCandidate(missing, world.base().clock.instant()));
        assertFalse(world.archive().isCandidate(reserved, world.base().clock.instant()));
        assertFalse(world.archive().isCandidate(archived, world.base().clock.instant()));
    }

    @Test
    void recordsOfficerBatchApprovalArchivesSelectedCandidatesAndAudits() throws Exception {
        World world = world();
        FolderRecord first = withActivity(world, folder(world, "F-1"), TODAY.minusMonths(7));
        FolderRecord second = withActivity(world, folder(world, "F-2"), TODAY.minusMonths(8));

        assertThrows(SecurityException.class, () -> world.archive().approveCandidates(
                world.clerk(), List.of(first.id(), second.id())));

        List<FolderRecord> approved = world.archive().approveCandidates(world.records(),
                List.of(first.id(), second.id()));

        assertEquals(2, approved.size());
        assertTrue(world.archive().findByNumber("F-1").orElseThrow().archived());
        assertTrue(world.archive().findByNumber("F-2").orElseThrow().archived());
        assertTrue(world.archive().candidates().isEmpty());

        boolean audited = world.base().storage.readEvents().stream()
                .anyMatch(event -> "ARCHIVE_APPROVED".equals(event.path("action").asText())
                        && "F-1".equals(event.path("folderNumber").asText())
                        && "records".equals(event.path("actor").asText()));
        assertTrue(audited, "Batch approval must be audited per folder with the actor.");

        FolderRecord restored = world.archive().restore(
                world.archive().findByNumber("F-1").orElseThrow(), world.records().username());
        assertFalse(restored.archived(), "Manual restore must keep working after batch approval.");
    }

    @Test
    void inactivityWindowComesFromPolicyConfiguration() throws Exception {
        World world = world();
        FolderRecord fourMonths = withActivity(world, folder(world, "F-4M"), TODAY.minusMonths(4));
        FolderRecord twoMonths = withActivity(world, folder(world, "F-2M"), TODAY.minusMonths(2));

        world.policies().update(world.admin(), new PolicyService.Policies(3, 7, 7, 3, 24, 24, 50, 60));

        List<FolderRecord> candidates = world.archive().candidates();
        assertEquals(List.of(fourMonths.id()), candidates.stream().map(FolderRecord::id).toList());
        assertFalse(world.archive().isCandidate(twoMonths, world.base().clock.instant()));
    }

    @Test
    void approvalSkipsFoldersThatBecameIneligible() throws Exception {
        World world = world();
        FolderRecord candidate = withActivity(world, folder(world, "F-1"), TODAY.minusMonths(7));
        assertTrue(world.archive().isCandidate(candidate, world.base().clock.instant()));

        FolderRecord borrowedNow = candidate.withState(false, "", FolderStatus.BORROWED,
                "Dr. Holder", "Ward A", "", TODAY.plusDays(3), TODAY);
        replaceFolder(world, borrowedNow);

        List<FolderRecord> approved = world.archive().approveCandidates(world.records(),
                List.of(candidate.id()));

        assertTrue(approved.isEmpty(), "A folder borrowed after the list was drawn must be skipped.");
        assertEquals(FolderStatus.BORROWED,
                world.archive().findByNumber("F-1").orElseThrow().status());
        assertFalse(world.archive().findByNumber("F-1").orElseThrow().archived());
    }

    private static FolderRecord renamed(FolderRecord folder, String newNumber) {
        return new FolderRecord(folder.id(), folder.patientId(), newNumber, folder.shelfCode(), folder.archived(),
                folder.archiveBox(), folder.status(), folder.borrower(), folder.department(), folder.runner(),
                folder.dueDate(), folder.lastActivity(), folder.createdAt(), folder.missingSince(),
                folder.claimByEmployeeId(), folder.claimRecordedBy(), folder.claimAt(), folder.claimExpiresAt(),
                folder.reservedForRequestId(), folder.reservedUntil(), folder.slotLabel());
    }

    @Test
    void renamingFolderWithActiveRequestsIsRejected() throws Exception {
        World world = world();
        FolderRecord folder = folder(world, "F-1");
        FolderRequest active = world.requests().create(world.admin(), "F-1", "", "Routine", false, "", "");
        assertTrue(active.active(), "Precondition: the folder has an active request.");

        IllegalArgumentException rejected = assertThrows(IllegalArgumentException.class,
                () -> world.archive().update(renamed(folder, "F-NEW"), world.admin().username()));
        assertTrue(rejected.getMessage().contains("F-1"), rejected.getMessage());
        assertTrue(rejected.getMessage().contains("active requests"), rejected.getMessage());
        assertTrue(world.archive().findByNumber("F-1").isPresent(),
                "A rejected rename must leave the stored folder number unchanged.");
        assertTrue(world.archive().findByNumber("F-NEW").isEmpty());

        FolderRecord free = folder(world, "F-2");
        FolderRecord renamedFree = world.archive().update(renamed(free, "F-2-NEW"), world.admin().username());
        assertEquals("F-2-NEW", renamedFree.folderNumber());
        assertTrue(world.archive().findByNumber("F-2-NEW").isPresent(),
                "Renaming a folder with no active requests must still work.");
        assertTrue(world.archive().findByNumber("F-2").isEmpty());
    }
}
