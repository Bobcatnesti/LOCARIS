package com.locaris.acceptance;

import com.locaris.identity.Roles;
import com.locaris.models.DashboardStats;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Shelf;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.DashboardService;
import com.locaris.services.NotificationService;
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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7 acceptance coverage: shelf classification boundaries, crowded/full
 * never blocking circulation, occupancy exclusions, optional exact slots, and
 * the extended dashboard metrics.
 */
class ShelfCapacityAcceptanceTest {
    @TempDir
    Path dataDir;

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 5);

    private record World(TestWorld base, Employee admin, Employee doctor, PatientService patients,
                         ShelfService shelves, ArchiveService archive, CirculationService circulation,
                         PolicyService policies, DashboardService dashboard) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        Employee doctor = base.employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR,
                "H-3001", "Ward A", "Mon-Fri 08:00-17:00", "doctor123", "recover123");
        PatientService patients = new PatientService(base.storage);
        ShelfService shelves = new ShelfService(base.storage);
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Shelf Patient", LocalDate.of(1980, 1, 1), "", "", admin.username());
        PolicyService policies = new PolicyService(base.storage, base.clock);
        ArchiveService archive = new ArchiveService(base.storage, patients, shelves, base.clock, policies);
        CirculationService circulation = new CirculationService(base.storage, archive);
        RequestService requests = new RequestService(base.storage, archive, policies,
                new NotificationService(base.storage, base.clock), base.clock);
        circulation.setRequestHook(requests);
        DashboardService dashboard = new DashboardService(base.storage, shelves, policies, archive,
                base.clock);
        return new World(base, admin, doctor, patients, shelves, archive, circulation, policies, dashboard);
    }

    private FolderRecord folder(World world, String number) throws Exception {
        var patient = world.patients().findByNumber("P-1").orElseThrow();
        return world.archive().create(patient.id(), number, "A-01", world.admin().username());
    }

    /** Fixture setup only: writes a folder state directly, bypassing service transitions under test elsewhere. */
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

    @Test
    void shelfCodeCannotBeRenamedButThresholdsCanChange() throws Exception {
        World world = world();
        Shelf shelf = world.shelves().findByCode("A-01").orElseThrow();
        Shelf renamed = new Shelf(shelf.id(), "B-02", shelf.crampedAt(), shelf.fullAt(), shelf.createdAt());
        assertThrows(IllegalArgumentException.class,
                () -> world.shelves().update(renamed, world.admin().username()),
                "Renaming a shelf code would orphan folders that reference it by code");
        Shelf updated = world.shelves().update(
                new Shelf(shelf.id(), "A-01", 40, 55, shelf.createdAt()), world.admin().username());
        assertEquals(40, updated.crampedAt());
        assertEquals(55, updated.fullAt());
    }

    @Test
    void classificationBoundariesAre49Available50To59Crowded60Full61Over() throws Exception {
        World world = world();
        Shelf shelf = world.shelves().findByCode("A-01").orElseThrow();

        assertEquals(ShelfService.CapacityStatus.AVAILABLE, world.shelves().status(shelf, 0));
        assertEquals(ShelfService.CapacityStatus.AVAILABLE, world.shelves().status(shelf, 49));
        assertEquals(ShelfService.CapacityStatus.CROWDED, world.shelves().status(shelf, 50));
        assertEquals(ShelfService.CapacityStatus.CROWDED, world.shelves().status(shelf, 59));
        assertEquals(ShelfService.CapacityStatus.FULL, world.shelves().status(shelf, 60));
        assertEquals(ShelfService.CapacityStatus.OVER_CAPACITY, world.shelves().status(shelf, 61));
    }

    @Test
    void crowdedOrFullShelvesNeverBlockCheckout() throws Exception {
        World world = world();
        world.shelves().create("S-01", 2, 3, world.admin().username());
        var patient = world.patients().findByNumber("P-1").orElseThrow();
        world.archive().create(patient.id(), "F-1", "S-01", world.admin().username());
        world.archive().create(patient.id(), "F-2", "S-01", world.admin().username());

        ShelfService.ShelfView view = world.shelves().views().stream()
                .filter(row -> row.shelf().code().equals("S-01")).findFirst().orElseThrow();
        assertEquals(ShelfService.CapacityStatus.CROWDED, view.status());

        assertDoesNotThrow(() -> world.circulation().checkout("F-1", world.doctor().displayName(),
                "Ward A", "", TODAY.plusDays(3), world.admin().username()));

        // FULL (3 on shelf) must not block either.
        world.archive().create(patient.id(), "F-3", "S-01", world.admin().username());
        world.archive().create(patient.id(), "F-4", "S-01", world.admin().username());
        ShelfService.ShelfView full = world.shelves().views().stream()
                .filter(row -> row.shelf().code().equals("S-01")).findFirst().orElseThrow();
        assertEquals(ShelfService.CapacityStatus.FULL, full.status());
        assertDoesNotThrow(() -> world.circulation().checkout("F-3", world.doctor().displayName(),
                "Ward A", "", TODAY.plusDays(3), world.admin().username()));

        // OVER_CAPACITY (more folders than the full threshold) must not
        // block checkout or even folder creation: classification never blocks.
        world.archive().create(patient.id(), "F-5", "S-01", world.admin().username());
        world.archive().create(patient.id(), "F-6", "S-01", world.admin().username());
        ShelfService.ShelfView over = world.shelves().views().stream()
                .filter(row -> row.shelf().code().equals("S-01")).findFirst().orElseThrow();
        assertEquals(ShelfService.CapacityStatus.OVER_CAPACITY, over.status());
        assertDoesNotThrow(() -> world.archive().create(patient.id(), "F-7", "S-01",
                world.admin().username()));
        assertDoesNotThrow(() -> world.circulation().checkout("F-2", world.doctor().displayName(),
                "Ward A", "", TODAY.plusDays(3), world.admin().username()));
    }

    @Test
    void occupancyCountsOnShelfAndReservedButExcludesBorrowedMissingArchived() throws Exception {
        World world = world();
        FolderRecord onShelf = folder(world, "F-SHELF");
        FolderRecord reserved = folder(world, "F-RESERVED");
        FolderRecord borrowed = folder(world, "F-BORROWED");
        FolderRecord missing = folder(world, "F-MISSING");
        FolderRecord archived = folder(world, "F-ARCHIVED");

        replaceFolder(world, reserved.withReservation("req-1",
                world.base().clock.instant().plusSeconds(3600)));
        replaceFolder(world, borrowed.withState(false, "", FolderStatus.BORROWED, "Dr. Who",
                "Ward A", "", TODAY.plusDays(3), TODAY));
        replaceFolder(world, missing.withState(false, "", FolderStatus.MISSING, "", "", "",
                null, TODAY).withMissingSince(TODAY));
        world.archive().archive(archived, world.admin().username());

        ShelfService.ShelfView view = world.shelves().views().stream()
                .filter(row -> row.shelf().code().equals("A-01")).findFirst().orElseThrow();
        assertEquals(2, view.occupied(),
                "Only the on-shelf and reserved folders occupy storage; borrowed, missing, archived do not.");
        assertTrue(onShelf.id().equals(world.archive().findByNumber("F-SHELF").orElseThrow().id()));
    }

    @Test
    void optionalSlotLabelIsStoredAndShownInLocation() throws Exception {
        World world = world();
        var patient = world.patients().findByNumber("P-1").orElseThrow();
        FolderRecord folder = world.archive().create(patient.id(), "F-SLOT", "A-01",
                "row 2, bay 3", world.admin().username());

        assertEquals("row 2, bay 3", folder.slotLabel());
        assertEquals("row 2, bay 3", world.archive().findByNumber("F-SLOT").orElseThrow().slotLabel());
        assertTrue(CirculationService.location(folder).contains("slot row 2, bay 3"),
                CirculationService.location(folder));
    }

    @Test
    void dashboardCountsAwaitingReservedMissingAndArchiveCandidates() throws Exception {
        World world = world();
        FolderRecord awaiting = folder(world, "F-AWAIT");
        replaceFolder(world, awaiting.withState(false, "", FolderStatus.BORROWED, "Dr. Who",
                "Ward A", "", TODAY.minusDays(4), TODAY));
        FolderRecord missing = folder(world, "F-MISSING");
        replaceFolder(world, missing.withState(false, "", FolderStatus.MISSING, "", "", "",
                null, TODAY).withMissingSince(TODAY.minusDays(8)));
        FolderRecord reserved = folder(world, "F-RESERVED");
        replaceFolder(world, reserved.withReservation("req-1",
                world.base().clock.instant().plusSeconds(3600)));
        FolderRecord candidate = folder(world, "F-CANDIDATE");
        replaceFolder(world, candidate.withState(false, "", FolderStatus.ON_SHELF, "", "", "",
                null, TODAY.minusMonths(6)));
        FolderRecord archived = folder(world, "F-ARCHIVED");
        world.archive().archive(archived, world.admin().username());

        DashboardStats stats = world.dashboard().stats();

        assertEquals(1, stats.awaitingConfirmation());
        assertEquals(1, stats.missing());
        assertEquals(1, stats.reserved());
        assertEquals(1, stats.archiveCandidates());
        assertEquals(1, stats.archived());
        assertEquals(1, stats.availableShelves());
    }

    @Test
    void thresholdsRemainEditablePerShelf() throws Exception {
        World world = world();
        Shelf shelf = world.shelves().findByCode("A-01").orElseThrow();
        Shelf updated = world.shelves().update(shelf.withThresholds(10, 20), world.admin().username());

        assertEquals(10, updated.crampedAt());
        assertEquals(20, updated.fullAt());
        assertEquals(ShelfService.CapacityStatus.AVAILABLE, world.shelves().status(updated, 9));
        assertEquals(ShelfService.CapacityStatus.CROWDED, world.shelves().status(updated, 10));
        assertEquals(ShelfService.CapacityStatus.FULL, world.shelves().status(updated, 20));
        assertEquals(ShelfService.CapacityStatus.OVER_CAPACITY, world.shelves().status(updated, 21));
    }

    @Test
    void dashboardStatisticsCompileWithTheExtendedRecord() throws Exception {
        World world = world();
        DashboardStats stats = world.dashboard().stats();
        assertEquals(0, stats.awaitingConfirmation());
        assertEquals(0, stats.reserved());
        assertEquals(0, stats.archiveCandidates());
        assertEquals(1, stats.patients());
        assertEquals(1, stats.availableShelves());
        assertEquals(List.of(), world.archive().candidates());
    }
}
