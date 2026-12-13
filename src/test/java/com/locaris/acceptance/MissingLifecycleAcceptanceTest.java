package com.locaris.acceptance;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Notification;
import com.locaris.models.LogEntry;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.MissingService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.ShelfService;
import com.locaris.storage.RecordStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance coverage for the 3-day / 7-day missing lifecycle, the 7-day
 * "still have it" claim, found-folder recovery, and in-app reminders.
 */
class MissingLifecycleAcceptanceTest {
    @TempDir
    Path dataDir;

    private static final LocalDate DUE = LocalDate.of(2026, 1, 5);

    private record World(TestWorld base, Employee admin, Employee doctor, Employee reception,
                         ArchiveService archive, CirculationService circulation, PolicyService policies,
                         NotificationService notifications, MissingService missing) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        Employee doctor = base.employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR,
                "H-1001", "Ward A", "Mon-Fri 08:00-17:00", "doctor123", "recover123");
        Employee reception = base.employees.create(admin, "front.desk", "Front Desk", Roles.RECEPTIONIST,
                "H-1002", "Reception", "", "reception123", "recover123");
        PatientService patients = new PatientService(base.storage);
        ShelfService shelves = new ShelfService(base.storage);
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", LocalDate.of(1980, 1, 1), "", "", admin.username());
        ArchiveService archive = new ArchiveService(base.storage, patients, shelves);
        CirculationService circulation = new CirculationService(base.storage, archive);
        PolicyService policies = new PolicyService(base.storage, base.clock);
        NotificationService notifications = new NotificationService(base.storage, base.clock);
        MissingService missing = new MissingService(base.storage, archive, notifications, policies, base.clock);
        return new World(base, admin, doctor, reception, archive, circulation, policies, notifications, missing);
    }

    private FolderRecord borrowed(World world) throws Exception {
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        world.archive().create(patient.id(), "F-1", "A-01", world.admin().username());
        return world.circulation().checkout("F-1", world.doctor().displayName(), "Ward A", "",
                DUE, world.admin().username());
    }

    @Test
    void doctorCanClaimOwnFolderBorrowedByEmployeeIdForm() throws Exception {
        // Audit regression: borrower stored as employee ID must resolve
        // for the self-claim check (former username/displayName-only
        // matching rejected it as "not held by your account").
        World world = world();
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        world.archive().create(patient.id(), "F-1", "A-01", world.admin().username());
        world.circulation().checkout("F-1", world.doctor().id(), "Ward A", "",
                DUE, world.admin().username());

        var view = world.missing().claim(world.doctor(), "F-1", world.doctor().id());
        assertEquals(world.doctor().id(), view.folder().claimByEmployeeId());
        assertTrue(world.missing().recipientFor(view.folder(), false).isPresent(),
                "ID-form borrower must resolve to the holder account for reminders");
    }

    @Test
    void threeDaysOverdueAwaitsConfirmationAndSevenDaysBecomesMissing() throws Exception {
        World world = world();
        borrowed(world);

        world.base().clock.advance(Duration.ofDays(2));
        world.missing().applyLifecycle();
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());
        assertEquals(0, world.missing().awaitingCount(), "Two days overdue must not yet await confirmation.");
        assertEquals(0, world.missing().missingCount());

        world.base().clock.advance(Duration.ofDays(1));
        world.missing().applyLifecycle();
        FolderRecord atThree = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(FolderStatus.BORROWED, atThree.status());
        assertEquals(1, world.missing().awaitingCount());
        assertEquals(0, world.missing().missingCount());

        world.base().clock.advance(Duration.ofDays(3));
        world.missing().applyLifecycle();
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status(),
                "Six days overdue must not yet be missing.");
        assertEquals(0, world.missing().missingCount());

        world.base().clock.advance(Duration.ofDays(1));
        world.missing().applyLifecycle();
        FolderRecord atSeven = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(FolderStatus.MISSING, atSeven.status());
        assertEquals(LocalDate.of(2026, 1, 12), atSeven.missingSince());
        assertEquals(1, world.missing().missingCount());
        assertEquals(MissingService.Stage.MISSING, world.missing().view(atSeven).stage());
    }

    @Test
    void validClaimKeepsFolderFromGoingMissingAndReconfirmExtendsIt() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));

        MissingService.MissingView claimed = world.missing().claim(world.admin(), "F-1", world.doctor().id());
        assertTrue(claimed.claimValid());
        assertEquals(MissingService.Stage.CLAIMED, claimed.stage());

        world.base().clock.advance(Duration.ofDays(3)); // day 7 overdue, claim valid until day 11
        world.missing().applyLifecycle();
        FolderRecord claimedFolder = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(FolderStatus.BORROWED, claimedFolder.status(),
                "A valid claim must prevent the automatic missing transition.");

        world.missing().reconfirmClaim(world.doctor(), "F-1"); // extends to day 14
        world.base().clock.advance(Duration.ofDays(4)); // day 11 overdue
        world.missing().applyLifecycle();
        assertEquals(FolderStatus.BORROWED, world.archive().findByNumber("F-1").orElseThrow().status());

        world.base().clock.advance(Duration.ofDays(5)); // day 16 overdue, claim expired on day 14
        world.missing().applyLifecycle();
        assertEquals(FolderStatus.MISSING, world.archive().findByNumber("F-1").orElseThrow().status());
    }

    @Test
    void stillHaveItRecordsClaimantRecorderAndTimestampForSevenDays() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));

        world.missing().claim(world.admin(), "F-1", world.doctor().id());

        FolderRecord claimed = world.archive().findByNumber("F-1").orElseThrow();
        assertEquals(world.doctor().id(), claimed.claimByEmployeeId());
        assertEquals(world.admin().username(), claimed.claimRecordedBy());
        assertEquals(world.base().clock.instant(), claimed.claimAt());
        assertEquals(world.base().clock.instant().plus(Duration.ofDays(7)), claimed.claimExpiresAt());
        assertTrue(claimed.hasActiveClaim(world.base().clock.instant()));
        assertFalse(claimed.hasActiveClaim(world.base().clock.instant().plus(Duration.ofDays(7))));
        assertNull(claimed.missingSince());
    }

    @Test
    void receptionCanMarkMissingFolderFoundAndDoctorCannot() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(7));
        world.missing().applyLifecycle();
        assertEquals(FolderStatus.MISSING, world.archive().findByNumber("F-1").orElseThrow().status());

        assertThrows(SecurityException.class,
                () -> world.missing().markFound(world.doctor(), "F-1"));

        FolderRecord found = world.missing().markFound(world.reception(), "F-1");
        assertEquals(FolderStatus.ON_SHELF, found.status());
        assertNull(found.missingSince());
        assertEquals("", found.claimByEmployeeId());
        assertEquals(0, world.missing().missingCount());
    }

    @Test
    void reminderIsInAppOncePerDayAndUnreadInRecipientInbox() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));

        world.missing().remind(world.admin(), "F-1", world.doctor().id());

        List<Notification> inbox = world.notifications().inbox(world.doctor());
        assertEquals(1, inbox.size());
        assertEquals(NotificationService.REMINDER, inbox.get(0).type());
        assertTrue(inbox.get(0).unread());
        assertEquals(1, world.notifications().unreadCount(world.doctor()));

        assertThrows(IllegalArgumentException.class,
                () -> world.missing().remind(world.admin(), "F-1", world.doctor().id()),
                "Only one reminder per folder is allowed each day.");

        world.base().clock.advance(Duration.ofDays(1));
        world.missing().remind(world.admin(), "F-1", world.doctor().id());
        assertEquals(2, world.notifications().inbox(world.doctor()).size());

        world.notifications().markRead(world.doctor(), inbox.get(0).id());
        assertEquals(1, world.notifications().unreadCount(world.doctor()));

        assertEquals(1, world.notifications().markAllRead(world.doctor()),
                "markAllRead must mark the recipient's remaining unread notification.");
        assertEquals(0, world.notifications().unreadCount(world.doctor()));

        assertTrue(world.notifications().inbox(world.reception()).isEmpty(),
                "Reminders must only appear in the addressed employee's inbox.");
    }

    @Test
    void selfServiceClaimAndReminderPermissionsAreEnforced() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));

        world.missing().claim(world.doctor(), "F-1", world.doctor().id());
        assertEquals(world.doctor().id(),
                world.archive().findByNumber("F-1").orElseThrow().claimByEmployeeId());

        assertThrows(SecurityException.class,
                () -> world.missing().remind(world.doctor(), "F-1", world.doctor().id()),
                "Doctors cannot send reminders; reception, Records, and admin can.");
    }

    @Test
    void manualMissingAndFoundWorkflowRecordsAuditAndDashboardReminder() throws Exception {
        World world = world();
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        world.archive().create(patient.id(), "F-2", "A-01", world.admin().username());

        assertThrows(SecurityException.class,
                () -> world.missing().markMissing(world.doctor(), "F-2"));

        FolderRecord missingFolder = world.missing().markMissing(world.reception(), "F-2");
        assertEquals(FolderStatus.MISSING, missingFolder.status());
        assertEquals(LocalDate.of(2026, 1, 5), missingFolder.missingSince());
        assertTrue(world.base().storage.readEvents().stream()
                .anyMatch(event -> "MISSING".equals(event.path("action").asText())
                        && "F-2".equals(event.path("folderNumber").asText())
                        && "front.desk".equals(event.path("actor").asText())));

        world.missing().remind(world.reception(), "F-2", world.doctor().id());
        assertEquals(world.base().clock.instant(), world.missing().view(missingFolder).lastReminder());

        FolderRecord found = world.missing().markFound(world.reception(), "F-2");
        assertEquals(FolderStatus.ON_SHELF, found.status());
    }

    @Test
    void deactivatedRecipientSnapshotCannotMarkNotificationsRead() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));
        world.missing().remind(world.admin(), "F-1", world.doctor().id());
        String notificationId = world.notifications().inbox(world.doctor()).get(0).id();

        // Deactivate in storage; world.doctor() remains a login-time snapshot
        // that still looks active and owns the notification.
        world.base().employees.setActive(world.admin(), world.doctor().id(), false);

        assertThrows(SecurityException.class,
                () -> world.notifications().markRead(world.doctor(), notificationId),
                "A mid-session-deactivated snapshot must not mutate notifications.");
        assertThrows(SecurityException.class,
                () -> world.notifications().markAllRead(world.doctor()));
        assertEquals(1, world.notifications().unreadCount(world.doctor()),
                "Rejected mark-read attempts must leave the notification unread.");
    }

    @Test
    void refreshAppliesLifecycleAndReturnsViews() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(7));

        List<MissingService.MissingView> views = world.missing().refresh();

        assertEquals(1, views.size());
        assertEquals(MissingService.Stage.MISSING, views.get(0).stage());
        assertEquals(FolderStatus.MISSING,
                world.archive().findByNumber("F-1").orElseThrow().status(),
                "refresh() must persist the lifecycle transition as well as return views.");
    }

    @Test
    void archiveAndRestoreEventsRecordLogEntries() throws Exception {
        World world = world();
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        FolderRecord folder = world.archive().create(patient.id(), "F-9", "A-01", world.admin().username());

        FolderRecord archived = world.archive().archive(folder, world.admin().username());
        LogEntry archiveTx = world.circulation().archiveEvent(folder, archived, world.admin().username());
        assertEquals("ARCHIVE", archiveTx.action());

        FolderRecord restored = world.archive().restore(archived, world.admin().username());
        LogEntry restoreTx = world.circulation().restoreEvent(archived, restored, world.admin().username());
        assertEquals("RESTORE", restoreTx.action());

        List<LogEntry> logEntries = world.base().storage.readList(Storage.LOGS, LogEntry.class);
        assertTrue(logEntries.stream().anyMatch(tx -> "ARCHIVE".equals(tx.action())
                && "F-9".equals(tx.folderNumber())));
        assertTrue(logEntries.stream().anyMatch(tx -> "RESTORE".equals(tx.action())
                && "F-9".equals(tx.folderNumber())));

        assertThrows(SecurityException.class,
                () -> world.circulation().archiveEvent(restored, archived, world.doctor().username()),
                "A non-archive-manager must not record archive events.");
    }

    @Test
    void claimViewRereadFailureIsLoggedAndClaimStillPersists() throws Exception {
        World world = world();
        borrowed(world);
        world.base().clock.advance(Duration.ofDays(4));

        // Fail notification reads once the CLAIM audit event lands, i.e.
        // exactly when claim() re-reads for its return view.
        ClaimViewFailingStore store = new ClaimViewFailingStore(world.base().storage);
        NotificationService notifications = new NotificationService(store, world.base().clock);
        MissingService missing = new MissingService(store, world.archive(), notifications,
                world.policies(), world.base().clock);

        Path logPath = dataDir.resolve("claim-view-failure.log");
        Logs.initialize(logPath);
        MissingService.MissingView claimed;
        try {
            claimed = missing.claim(world.admin(), "F-1", world.doctor().id());
        } finally {
            Logs.close();
        }

        assertTrue(claimed.claimValid(),
                "A failed view re-read must fall back to the locally built view, not fail the claim.");
        assertEquals(world.doctor().id(),
                world.archive().findByNumber("F-1").orElseThrow().claimByEmployeeId(),
                "The claim itself must stay persisted.");
        String log = Files.readString(logPath);
        assertTrue(log.contains("Failed to re-read claimed folder F-1"),
                "The view re-read failure must be logged, not swallowed: " + log);
    }

    /**
     * Delegating store that starts failing notification reads (and returns
     * a fresh stamp each time, forcing an index rebuild) after the CLAIM
     * audit event is appended.
     */
    private static final class ClaimViewFailingStore implements RecordStore {
        private final RecordStore delegate;
        private boolean failNotificationReads;
        private int stampSequence;

        ClaimViewFailingStore(RecordStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> List<T> readList(String filename, Class<T> type) throws IOException {
            if (failNotificationReads && Storage.NOTIFICATIONS.equals(filename)) {
                throw new IOException("simulated notification re-read failure");
            }
            return delegate.readList(filename, type);
        }

        @Override
        public <T> void writeList(String filename, List<T> records) throws IOException {
            delegate.writeList(filename, records);
        }

        @Override
        public void appendEvent(Map<String, String> event) throws IOException {
            delegate.appendEvent(event);
            if ("CLAIM".equals(event.get("action"))) {
                failNotificationReads = true;
            }
        }

        @Override
        public String recordStamp(String filename) {
            if (failNotificationReads) {
                return "failing-" + (++stampSequence);
            }
            return delegate.recordStamp(filename);
        }
    }
}
