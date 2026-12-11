package com.locaris.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.RequestStatus;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.RequestService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance coverage for the request queue and reservation holds:
 * priority/FIFO ordering, duplicate rejection, reserve-on-return, hold expiry,
 * release override, fulfillment checkout, direct-checkout auto-close, and
 * unavailable folders.
 */
class QueueReservationAcceptanceTest {
    @TempDir
    Path dataDir;

    private static final LocalDate DUE = LocalDate.of(2026, 1, 5);

    private record World(TestWorld base, Employee admin, Employee doctor, Employee reception,
                         Employee clerk, Employee records, ArchiveService archive,
                         CirculationService circulation, PolicyService policies,
                         NotificationService notifications, RequestService requests) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        Employee doctor = base.employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR,
                "H-1001", "Ward A", "Mon-Fri 08:00-17:00", "doctor123", "recover123");
        Employee reception = base.employees.create(admin, "front.desk", "Front Desk", Roles.RECEPTIONIST,
                "H-1002", "Reception", "", "reception123", "recover123");
        Employee clerk = base.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                "H-1003", "Records", "", "clerk1234", "recover123");
        Employee records = base.employees.create(admin, "records", "Records Officer", Roles.RECORDS_OFFICER,
                "H-1004", "Records", "", "records123", "recover123");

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
        return new World(base, admin, doctor, reception, clerk, records, archive, circulation,
                policies, notifications, requests);
    }

    private FolderRecord folder(World world, String number) throws Exception {
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        return world.archive().create(patient.id(), number, "A-01", world.admin().username());
    }

    private FolderRequest request(World world, Employee actor, String number, String requesterId,
                                  String priority, boolean reserve) throws Exception {
        return world.requests().create(actor, number, requesterId, priority, reserve, "", "");
    }

    private static Employee withRoleAndVerified(Employee employee, String role, boolean verified) {
        return new Employee(employee.id(), employee.username(), employee.displayName(), role,
                employee.hospitalId(), employee.department(), employee.schedule(), verified,
                employee.verifiedBy(), employee.verifiedAt(), employee.passwordHash(),
                employee.recoveryHash(), employee.createdAt(), employee.active());
    }

    @Test
    void queueOrdersByPriorityThenOldestAndRejectsDuplicates() throws Exception {
        World world = world();
        folder(world, "F-1");

        FolderRequest routine = request(world, world.doctor(), "F-1", "", "Routine", false);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest emergency = request(world, world.reception(), "F-1", "", "Emergency", false);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest urgent = request(world, world.clerk(), "F-1", "", "Urgent", false);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest routineSecond = request(world, world.records(), "F-1", "", "Routine", false);

        List<FolderRequest> queue = world.requests().queue();
        assertEquals(List.of(emergency.id(), urgent.id(), routine.id(), routineSecond.id()),
                queue.stream().map(FolderRequest::id).toList(),
                "Emergency first, then Urgent, then Routines oldest-first (FIFO within a priority).");

        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class,
                () -> request(world, world.doctor(), "F-1", "", "Routine", false));
        assertTrue(duplicate.getMessage().contains("already exists"));
    }

    @Test
    void reserveOnReturnHoldBlocksOthersAndSeparatesFifoQueue() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());

        FolderRequest first = request(world, world.reception(), "F-1", "", "Emergency", true);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.doctor(), "F-1", "", "Routine", true);
        assertEquals(RequestStatus.QUEUED, world.requests().findById(first.id()).orElseThrow().status());

        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());

        FolderRequest held = world.requests().findById(first.id()).orElseThrow();
        assertEquals(RequestStatus.RESERVED, held.status());
        assertNotNull(held.reservedUntil());
        FolderRecord onShelf = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(first.id(), onShelf.reservedForRequestId());
        assertTrue(onShelf.hasActiveReservation(world.base().clock.instant()));

        SecurityException blocked = assertThrows(SecurityException.class,
                () -> world.circulation().checkout("F-1", world.clerk().displayName(), "Records",
                        "", DUE, world.admin().username()));
        assertTrue(blocked.getMessage().contains("reserved for"));

        world.circulation().checkout("F-1", "Front Desk", "Reception", "", DUE,
                world.admin().username());
        assertEquals(RequestStatus.FULFILLED, world.requests().findById(first.id()).orElseThrow().status());
        assertEquals(RequestStatus.QUEUED, world.requests().findById(second.id()).orElseThrow().status());
    }

    @Test
    void expiredHoldPromotesTheNextRequest() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());

        FolderRequest first = request(world, world.reception(), "F-1", "", "Emergency", true);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.doctor(), "F-1", "", "Routine", true);
        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());

        world.base().clock.advance(Duration.ofHours(23).plusMinutes(59));
        world.requests().refresh();
        assertEquals(RequestStatus.RESERVED, world.requests().findById(first.id()).orElseThrow().status(),
                "The hold must still be live one minute before its 24-hour expiry.");

        world.base().clock.advance(Duration.ofMinutes(2));
        world.requests().refresh();

        assertEquals(RequestStatus.EXPIRED, world.requests().findById(first.id()).orElseThrow().status());
        FolderRequest promoted = world.requests().findById(second.id()).orElseThrow();
        assertEquals(RequestStatus.RESERVED, promoted.status());
        assertEquals(second.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
    }

    @Test
    void recordsOfficerReleasesHoldWithReasonWhileOthersAreDenied() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());
        FolderRequest first = request(world, world.reception(), "F-1", "", "Emergency", true);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.doctor(), "F-1", "", "Routine", true);
        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());

        assertThrows(SecurityException.class,
                () -> world.requests().release(world.clerk(), first.id(), "Clerk override"));
        assertThrows(IllegalArgumentException.class,
                () -> world.requests().release(world.records(), first.id(), " "));

        world.requests().release(world.records(), first.id(), "Patient moved wards");

        FolderRequest released = world.requests().findById(first.id()).orElseThrow();
        assertEquals(RequestStatus.EXPIRED, released.status());
        assertTrue(released.reason().contains("Patient moved wards"));
        assertEquals(RequestStatus.RESERVED, world.requests().findById(second.id()).orElseThrow().status());

        boolean audited = world.base().storage.readEvents().stream()
                .anyMatch(event -> "HOLD_OVERRIDE".equals(event.path("action").asText())
                        && "Patient moved wards".equals(event.path("reason").asText())
                        && "records".equals(event.path("actor").asText()));
        assertTrue(audited, "Hold release must be audited with its reason.");
    }

    @Test
    void fulfillmentChecksOutToRequesterAndRecordsRunner() throws Exception {
        World world = world();
        folder(world, "F-1");
        FolderRequest request = request(world, world.doctor(), "F-1", "", "Urgent", false);

        world.requests().fulfill(world.records(), request.id(), "Runner One");

        FolderRecord folder = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(FolderStatus.BORROWED, folder.status());
        assertEquals("Dr. Who", folder.borrower());
        assertEquals("Ward A", folder.department());
        assertEquals("Runner One", folder.runner());
        assertEquals(RequestStatus.FULFILLED, world.requests().findById(request.id()).orElseThrow().status());

        boolean checkedOutTransaction = world.base().storage
                .readList(com.locaris.modules.Storage.TRANSACTIONS, com.locaris.models.Transaction.class)
                .stream()
                .anyMatch(transaction -> "CHECKOUT".equals(transaction.action())
                        && "F-1".equals(transaction.folderNumber())
                        && "Dr. Who".equals(transaction.borrower())
                        && "Runner One".equals(transaction.runner()));
        assertTrue(checkedOutTransaction, "Fulfilling a request must record a checkout transaction.");
    }

    @Test
    void directCheckoutAutoClosesMatchingRequest() throws Exception {
        World world = world();
        folder(world, "F-1");
        FolderRequest request = request(world, world.doctor(), "F-1", "", "Routine", false);
        assertEquals(RequestStatus.READY, world.requests().findById(request.id()).orElseThrow().status());

        world.circulation().checkout("F-1", "Dr. Who", "Ward A", "", DUE, world.admin().username());

        assertEquals(RequestStatus.FULFILLED, world.requests().findById(request.id()).orElseThrow().status());
    }

    @Test
    void borrowedMissingAndArchivedFoldersCannotBeFulfilled() throws Exception {
        World world = world();
        folder(world, "F-1");
        folder(world, "F-2");
        folder(world, "F-3");

        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());
        FolderRequest borrowed = request(world, world.reception(), "F-1", "", "Routine", false);
        IllegalArgumentException borrowedError = assertThrows(IllegalArgumentException.class,
                () -> world.requests().fulfill(world.records(), borrowed.id(), ""));
        assertTrue(borrowedError.getMessage().contains("borrowed"));
        assertTrue(world.requests().findById(borrowed.id()).orElseThrow().active());

        world.circulation().markMissing("F-2", world.admin().username());
        FolderRequest missing = request(world, world.reception(), "F-2", "", "Routine", false);
        assertEquals(RequestStatus.UNAVAILABLE, missing.status());
        assertTrue(missing.reason().contains("missing"));
        assertThrows(IllegalArgumentException.class,
                () -> world.requests().fulfill(world.records(), missing.id(), ""));

        FolderRecord archivedFolder = world.archive().findByNumber("F-3").orElseThrow();
        world.archive().archive(archivedFolder, world.admin().username());
        FolderRequest archived = request(world, world.reception(), "F-3", "", "Routine", false);
        assertEquals(RequestStatus.UNAVAILABLE, archived.status());
        assertTrue(archived.reason().contains("archived"));
        assertThrows(IllegalArgumentException.class,
                () -> world.requests().fulfill(world.records(), archived.id(), ""));
    }

    @Test
    void onlyReceptionOrAdminMayRequestForAnotherEmployee() throws Exception {
        World world = world();
        folder(world, "F-1");

        assertThrows(SecurityException.class,
                () -> world.requests().create(world.clerk(), "F-1", world.doctor().id(),
                        "Routine", false, "", ""));

        FolderRequest onBehalf = world.requests().create(world.reception(), "F-1",
                world.doctor().id(), "Urgent", false, "", "");
        assertEquals(world.doctor().id(), onBehalf.requesterEmployeeId());
        assertEquals("Dr. Who", onBehalf.requesterName());

        folder(world, "F-2");
        FolderRequest byUsername = world.requests().create(world.reception(), "F-2",
                "dr.who", "Routine", false, "", "");
        assertEquals(world.doctor().id(), byUsername.requesterEmployeeId(),
                "The request form also accepts a username.");

        folder(world, "F-3");
        FolderRequest byAdmin = world.requests().create(world.admin(), "F-3",
                world.clerk().id(), "Routine", false, "", "");
        assertEquals(world.clerk().id(), byAdmin.requesterEmployeeId(),
                "An administrator may also request on another employee's behalf.");
    }

    @Test
    void reservedCheckoutAcceptsRequesterUsername() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());
        // Reception requests a reserve-on-return hold FOR the doctor.
        FolderRequest request = request(world, world.reception(), "F-1", world.doctor().id(),
                "Emergency", true);
        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(request.id()).orElseThrow().status());

        // The holder checks out typing their username instead of display name.
        world.circulation().checkout("F-1", world.doctor().username(), "Ward A", "", DUE,
                world.admin().username());

        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());
        assertEquals(RequestStatus.FULFILLED, world.requests().findById(request.id()).orElseThrow().status());
    }

    @Test
    void cancellingReservedHoldPromotesNextRequest() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());
        FolderRequest first = request(world, world.doctor(), "F-1", "", "Emergency", true);
        FolderRequest second = request(world, world.clerk(), "F-1", "", "Routine", true);
        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(first.id()).orElseThrow().status());

        world.requests().cancel(world.doctor(), first.id(), "No longer needed");

        assertEquals(RequestStatus.CANCELLED, world.requests().findById(first.id()).orElseThrow().status());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(second.id()).orElseThrow().status());
        assertEquals(second.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
    }

    @Test
    void queuePersistsAcrossServiceInstances() throws Exception {
        World world = world();
        folder(world, "F-1");
        FolderRequest request = request(world, world.doctor(), "F-1", "", "Emergency", false);

        PolicyService policies = new PolicyService(world.base().storage, world.base().clock);
        NotificationService notifications = new NotificationService(world.base().storage, world.base().clock);
        RequestService reopened = new RequestService(world.base().storage, world.archive(), policies,
                notifications, world.base().clock);

        assertEquals(request.id(), reopened.list().get(0).id());
        assertEquals(RequestStatus.READY, reopened.queue().get(0).status());
        boolean audited = world.base().storage.readEvents().stream()
                .anyMatch(event -> "REQUEST_CREATED".equals(event.path("action").asText())
                        && "F-1".equals(event.path("folderNumber").asText())
                        && "dr.who".equals(event.path("actor").asText()));
        assertTrue(audited, "Request creation must be audited.");
    }

    @Test
    void unknownRoleCannotEnqueueButUnverifiedClinicianCan() throws Exception {
        World world = world();
        folder(world, "F-1");

        // Simulate hand-edited legacy accounts: an unrecognized role, and a
        // clinician who has not been verified yet.
        List<Employee> employees = new ArrayList<>(
                world.base().storage.readList(Storage.EMPLOYEES, Employee.class));
        for (int i = 0; i < employees.size(); i++) {
            Employee employee = employees.get(i);
            if (employee.username().equals("clerk.one")) {
                employees.set(i, withRoleAndVerified(employee, "Wizard", employee.verified()));
            } else if (employee.username().equals("dr.who")) {
                employees.set(i, withRoleAndVerified(employee, employee.role(), false));
            }
        }
        world.base().storage.writeList(Storage.EMPLOYEES, employees);

        assertThrows(SecurityException.class,
                () -> request(world, world.clerk(), "F-1", "", "Routine", false));
        IllegalArgumentException onBehalf = assertThrows(IllegalArgumentException.class,
                () -> world.requests().create(world.reception(), "F-1", world.clerk().id(),
                        "Routine", false, "", ""));
        assertTrue(onBehalf.getMessage().contains("recognized role"));

        FolderRequest queued = request(world, world.doctor(), "F-1", "", "Routine", false);
        assertTrue(queued.active(),
                "Verification gates folder custody at fulfillment, not enqueueing a request.");
        assertEquals(world.doctor().id(), queued.requesterEmployeeId());
    }

    @Test
    void failedNotificationIsLoggedAndDoesNotUndoRequestCreation() throws Exception {
        World world = world();
        folder(world, "F-1");

        Path logFile = dataDir.resolve("logs/notify-quietly-test.log");
        Logs.initialize(logFile);
        FolderRequest request;
        try {
            Files.writeString(world.base().storage.recordPath(Storage.NOTIFICATIONS), "not json");
            request = request(world, world.doctor(), "F-1", "", "Routine", false);
        } finally {
            Logs.close();
        }

        assertTrue(request.active(), "A failed notification must not undo the queue action.");
        String log = Files.readString(logFile);
        assertTrue(log.contains("Failed to send REQUEST_READY notification to " + world.doctor().id()), log);
    }

    @Test
    void expiredHoldCannotBeFulfilledWithoutRefresh() throws Exception {
        World world = world();
        folder(world, "F-1");
        world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "", DUE,
                world.admin().username());

        FolderRequest first = request(world, world.reception(), "F-1", "", "Emergency", true);
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.doctor(), "F-1", "", "Routine", true);
        world.circulation().returnFolder("F-1", world.doctor().displayName(), world.admin().username());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(first.id()).orElseThrow().status());

        // 25h past the 24h hold, deliberately without an explicit refresh():
        // stored state is still stale RESERVED here.
        world.base().clock.advance(Duration.ofHours(25));
        assertEquals(RequestStatus.RESERVED, world.requests().findById(first.id()).orElseThrow().status(),
                "Precondition: no refresh has run, so the expired hold is still stored as RESERVED.");

        IllegalArgumentException expired = assertThrows(IllegalArgumentException.class,
                () -> world.requests().fulfill(world.records(), first.id(), ""));
        assertTrue(expired.getMessage().contains("Only queued, ready, or reserved requests can be fulfilled."),
                expired.getMessage());
        assertEquals(RequestStatus.EXPIRED, world.requests().findById(first.id()).orElseThrow().status(),
                "fulfill must refresh first, expiring the stale hold.");
        FolderRequest promoted = world.requests().findById(second.id()).orElseThrow();
        assertEquals(RequestStatus.RESERVED, promoted.status());
        assertEquals(second.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());

        FolderRequest fulfilled = world.requests().fulfill(world.records(), second.id(), "Runner One");
        assertEquals(RequestStatus.FULFILLED, fulfilled.status());
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());
    }

    @Test
    void unavailableClearsReservationAndPromotesNextRequest() throws Exception {
        World world = world();
        folder(world, "F-1");
        folder(world, "F-2");

        // On-shelf folder: reserve-on-return promotes the first request immediately.
        FolderRequest first = request(world, world.doctor(), "F-1", "", "Emergency", true);
        assertEquals(RequestStatus.RESERVED, world.requests().findById(first.id()).orElseThrow().status());
        assertEquals(first.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.clerk(), "F-1", "", "Routine", true);
        assertEquals(RequestStatus.QUEUED, world.requests().findById(second.id()).orElseThrow().status());

        // A lone holder on a second folder, to assert the reservation is
        // cleared outright (not just handed to a successor).
        FolderRequest lone = request(world, world.reception(), "F-2", "", "Routine", true);
        assertEquals(RequestStatus.RESERVED, world.requests().findById(lone.id()).orElseThrow().status());
        assertEquals(lone.id(), world.archive().findByNumber("F-2").orElseThrow().reservedForRequestId());

        world.base().employees.setActive(world.admin(), world.doctor().id(), false);
        world.base().employees.setActive(world.admin(), world.reception().id(), false);

        world.requests().refresh();

        assertEquals(RequestStatus.UNAVAILABLE, world.requests().findById(first.id()).orElseThrow().status());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(second.id()).orElseThrow().status(),
                "Clearing the unavailable holder's reservation must let step-3 promotion hand off to the next request.");
        assertEquals(second.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
        assertEquals(RequestStatus.UNAVAILABLE, world.requests().findById(lone.id()).orElseThrow().status());
        assertTrue(world.archive().findByNumber("F-2").orElseThrow().reservedForRequestId().isBlank(),
                "The unavailable holder's folder reservation must be cleared, not left stalling until reservedUntil.");

        FolderRequest fulfilled = world.requests().fulfill(world.records(), second.id(), "");
        assertEquals(RequestStatus.FULFILLED, fulfilled.status());
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());
    }

    @Test
    void legacyTerminalHolderDoesNotStallQueue() throws Exception {
        World world = world();
        folder(world, "F-1");

        // On-shelf folder: reserve-on-return promotes the first request immediately.
        FolderRequest holder = request(world, world.doctor(), "F-1", "", "Emergency", true);
        assertEquals(RequestStatus.RESERVED, world.requests().findById(holder.id()).orElseThrow().status());
        assertEquals(holder.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
        world.base().clock.advance(Duration.ofMinutes(1));
        FolderRequest second = request(world, world.clerk(), "F-1", "", "Routine", true);
        assertEquals(RequestStatus.QUEUED, world.requests().findById(second.id()).orElseThrow().status());

        // Manufacture legacy pre-fix persisted state by direct storage write:
        // the holder request is already terminal (UNAVAILABLE) in storage
        // only, while the folder still points at it with a future
        // reservedUntil. Current cancel/deactivation paths clear the folder
        // correctly, and refresh() step 2 only clears on the transition to
        // UNAVAILABLE, so neither public path can leave this state behind --
        // it models a pre-fix/partial-write survivor instead.
        List<FolderRequest> stored = new ArrayList<>(
                world.base().storage.readList(Storage.REQUESTS, FolderRequest.class));
        for (int i = 0; i < stored.size(); i++) {
            if (stored.get(i).id().equals(holder.id())) {
                stored.set(i, stored.get(i).withStatus(RequestStatus.UNAVAILABLE,
                        world.base().clock.instant(), "Requester account is unavailable"));
            }
        }
        world.base().storage.writeList(Storage.REQUESTS, stored);

        // Precondition: terminal holder, but the folder reservation is untouched.
        assertEquals(RequestStatus.UNAVAILABLE, world.requests().findById(holder.id()).orElseThrow().status());
        FolderRecord legacyFolder = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(holder.id(), legacyFolder.reservedForRequestId());
        assertTrue(legacyFolder.hasActiveReservation(world.base().clock.instant()),
                "Precondition: the legacy folder reservation is still within its reservedUntil window.");

        // Move inside the 120-minute expiring-notification window (still well
        // before the holder's 24-hour reservedUntil) so a stall would also
        // notifyExpiring the dead requester.
        world.base().clock.advance(Duration.ofHours(23));

        world.requests().refresh();

        assertEquals(RequestStatus.UNAVAILABLE, world.requests().findById(holder.id()).orElseThrow().status());
        assertEquals(RequestStatus.RESERVED, world.requests().findById(second.id()).orElseThrow().status(),
                "A terminal holder left on the folder must not stall step-3 promotion until reservedUntil.");
        assertEquals(second.id(), world.archive().findByNumber("F-1").orElseThrow().reservedForRequestId());
        assertTrue(world.notifications().inbox(world.doctor()).stream()
                        .noneMatch(notification -> NotificationService.RESERVATION_EXPIRING.equals(notification.type())
                                && "F-1".equals(notification.folderNumber())),
                "No expiring-hold notification may go to the terminal holder.");

        FolderRequest fulfilled = world.requests().fulfill(world.records(), second.id(), "");
        assertEquals(RequestStatus.FULFILLED, fulfilled.status());
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());
    }
}
