package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Notification;
import com.locaris.models.LogEntry;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Missing-folder lifecycle, claims, found recovery, and in-app reminders.
 *
 * <p>Stages are derived from the due date and policy values. A borrowed folder
 * enters <em>awaiting confirmation</em> after three overdue days. At seven days
 * with no valid claim it becomes <em>missing</em>. A valid claim keeps the
 * folder out of the missing state for seven days and can be re-confirmed.
 * Reception or Records can mark a missing folder found.</p>
 */
public final class MissingService {
    public enum Stage { NOT_OVERDUE, OVERDUE, AWAITING_CONFIRMATION, CLAIMED, MISSING }

    public record MissingView(
            FolderRecord folder,
            Stage stage,
            long daysOverdue,
            long daysMissing,
            boolean claimValid,
            String claimant,
            Instant lastReminder
    ) {
    }

    private final RecordStore storage;
    private final ArchiveService archive;
    private final NotificationService notifications;
    private final PolicyService policies;
    private final AuthorizationService authorization;
    private final Clock clock;

    public MissingService(RecordStore storage, ArchiveService archive, NotificationService notifications,
                          PolicyService policies, Clock clock) {
        this.storage = storage;
        this.archive = archive;
        this.notifications = notifications;
        this.policies = policies;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    /** Applies 3-day and 7-day transitions, then returns every relevant folder. */
    public List<MissingView> refresh() throws IOException {
        // Lifecycle application and the view pass are one compound: holding
        // the storage monitor (reentrant for applyLifecycle) keeps other
        // threads from mutating between the transitions and the views.
        synchronized (storage) {
            applyLifecycle();
            return views();
        }
    }

    public List<MissingView> views() throws IOException {
        // Load each backing file once per pass instead of once per folder:
        // employees, notifications, and policies were previously re-read for
        // every folder, which dominated dashboard rendering time.
        PolicyService.Policies policy = policies.loadOrDefaults();
        Map<String, Employee> employeeById = new LinkedHashMap<>();
        for (Employee employee : employees()) {
            employeeById.put(employee.id(), employee);
        }
        Map<String, Instant> lastReminders = new LinkedHashMap<>();
        for (Notification notification : notifications.list()) {
            if (!NotificationService.REMINDER.equals(notification.type())
                    || notification.createdAt() == null) {
                continue;
            }
            lastReminders.merge(notification.folderNumber().toUpperCase(Locale.ROOT),
                    notification.createdAt(), (a, b) -> a.isAfter(b) ? a : b);
        }
        List<MissingView> views = new ArrayList<>();
        for (FolderRecord folder : folders()) {
            MissingView view = view(folder, policy, employeeById, lastReminders);
            if (view.stage() != Stage.NOT_OVERDUE) views.add(view);
        }
        return views;
    }

    /**
     * Role-scoped views for display (D10): missing handlers see all
     * views; everyone else sees only folders they hold or run.
     */
    public List<MissingView> viewsFor(Employee actor) throws IOException {
        List<MissingView> views = views();
        if (actor == null) {
            // Fail closed: no actor, no views (internal callers use views()).
            return List.of();
        }
        if (Roles.canHandleMissing(actor)) {
            return views;
        }
        return views.stream()
                .filter(view -> AuthorizationService.matchesEmployee(view.folder().borrower(), actor)
                        || AuthorizationService.matchesEmployee(view.folder().runner(), actor))
                .toList();
    }

    public List<MissingView> awaitingConfirmation() throws IOException {
        return views().stream()
                .filter(view -> view.folder().status() == FolderStatus.BORROWED)
                .filter(view -> view.stage() == Stage.AWAITING_CONFIRMATION || view.stage() == Stage.CLAIMED)
                .toList();
    }

    public List<MissingView> missing() throws IOException {
        return views().stream()
                .filter(view -> view.folder().status() == FolderStatus.MISSING)
                .toList();
    }

    public int awaitingCount() throws IOException {
        return awaitingConfirmation().size();
    }

    public int missingCount() throws IOException {
        return missing().size();
    }

    public MissingView view(FolderRecord folder) throws IOException {
        PolicyService.Policies policy = policies.loadOrDefaults();
        Map<String, Employee> employeeById = new LinkedHashMap<>();
        for (Employee employee : employees()) {
            employeeById.put(employee.id(), employee);
        }
        Map<String, Instant> lastReminders = new LinkedHashMap<>();
        Instant last = notifications.lastReminder(folder.folderNumber()).orElse(null);
        if (last != null) {
            lastReminders.put(folder.folderNumber().toUpperCase(Locale.ROOT), last);
        }
        return view(folder, policy, employeeById, lastReminders);
    }

    private MissingView view(FolderRecord folder, PolicyService.Policies policy,
                             Map<String, Employee> employeeById, Map<String, Instant> lastReminders) {
        LocalDate today = LocalDate.now(clock);
        Instant now = clock.instant();
        long overdue = overdueDays(folder, today);
        long daysMissing = folder.missingSince() == null ? 0 : Math.max(0,
                ChronoUnit.DAYS.between(folder.missingSince(), today));
        boolean validClaim = folder.hasActiveClaim(now);

        Stage stage;
        if (folder.status() == FolderStatus.MISSING) {
            stage = validClaim ? Stage.CLAIMED : Stage.MISSING;
        } else if (folder.status() == FolderStatus.BORROWED) {
            if (overdue >= policy.missingAfterDays() && !validClaim) {
                stage = Stage.MISSING;
            } else if (overdue >= policy.awaitingConfirmationDays() && validClaim) {
                stage = Stage.CLAIMED;
            } else if (overdue >= policy.awaitingConfirmationDays()) {
                stage = Stage.AWAITING_CONFIRMATION;
            } else if (overdue > 0) {
                stage = Stage.OVERDUE;
            } else {
                stage = Stage.NOT_OVERDUE;
            }
        } else {
            stage = Stage.NOT_OVERDUE;
        }

        Employee claimantEmployee = employeeById.get(folder.claimByEmployeeId());
        String claimant = folder.claimByEmployeeId().isBlank() ? ""
                : claimantEmployee == null ? folder.claimByEmployeeId()
                        : claimantEmployee.displayName();
        Instant lastReminder = lastReminders.get(folder.folderNumber().toUpperCase(Locale.ROOT));
        return new MissingView(folder, stage, overdue, daysMissing, validClaim, claimant, lastReminder);
    }

    /**
     * Persists lifecycle changes and sends at most one notification per folder
     * and type per day. Safe to call at startup, daily, or before rendering.
     */
    public int applyLifecycle() throws IOException {
        // Whole read-modify-write under the storage monitor: the daily
        // scheduler thread must not interleave with UI mutations.
        synchronized (storage) {
            return applyLifecycleLocked();
        }
    }

    private int applyLifecycleLocked() throws IOException {
        PolicyService.Policies policy = policies.loadOrDefaults();
        LocalDate today = LocalDate.now(clock);
        Instant now = clock.instant();
        List<FolderRecord> folders = folders();
        List<LogEntry> existingLogEntries = storage.readList(Storage.LOGS, LogEntry.class);
        List<Notification> existingNotifications = notifications.list();
        // Latest MISSING logEntry/notification date per folder, built once
        // per pass so backfill checks stay O(1) at large data volumes.
        Map<String, LocalDate> missingTxMaxDate = new HashMap<>();
        for (LogEntry logEntry : existingLogEntries) {
            if (logEntry != null && "MISSING".equals(logEntry.action())
                    && logEntry.timestamp() != null) {
                missingTxMaxDate.merge(logEntry.folderNumber().toUpperCase(Locale.ROOT),
                        LocalDate.ofInstant(logEntry.timestamp(), clock.getZone()),
                        (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        Map<String, LocalDate> missingNotifMaxDate = new HashMap<>();
        for (Notification notification : existingNotifications) {
            if (notification != null && NotificationService.MISSING.equals(notification.type())
                    && notification.createdAt() != null) {
                missingNotifMaxDate.merge(notification.folderNumber().toUpperCase(Locale.ROOT),
                        LocalDate.ofInstant(notification.createdAt(), clock.getZone()),
                        (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        int changed = 0;
        // LogEntries and notifications are collected during the pass and
        // only persisted/sent after the folder transitions themselves are
        // written, so an IO failure cannot announce unpersisted changes.
        List<LogEntry> pendingLogEntries = new ArrayList<>();
        List<Notification> pendingNotifications = new ArrayList<>();

        for (int i = 0; i < folders.size(); i++) {
            FolderRecord folder = folders.get(i);
            if (folder.status() == FolderStatus.BORROWED && folder.dueDate() != null) {
                long overdue = overdueDays(folder, today);
                boolean validClaim = folder.hasActiveClaim(now);
                if (overdue >= policy.missingAfterDays() && !validClaim) {
                    FolderRecord missing = folder.withStatus(FolderStatus.MISSING, today)
                            .withMissingSince(today)
                            .clearClaim();
                    folders.set(i, missing);
                    changed++;
                    pendingLogEntries.add(makeLogEntry("MISSING", missing, "system", missing.borrower(),
                            missing.department(), missing.runner(), CirculationService.location(folder), "missing",
                            "Automatically marked missing after " + overdue + " overdue days"));
                    notifyStage(missing, NotificationService.MISSING,
                            missing.folderNumber() + " is now marked missing after " + overdue
                                    + " overdue days.", pendingNotifications);
                    continue;
                }
                if (folder.claimAt() != null && !validClaim) {
                    notifyStage(folder, NotificationService.CLAIM_EXPIRED,
                            "The claim for " + folder.folderNumber()
                                    + " expired. Please re-confirm whether you still have it.", pendingNotifications);
                }
                if (overdue >= policy.awaitingConfirmationDays()) {
                    notifyStage(folder, NotificationService.AWAITING_CONFIRMATION,
                            folder.folderNumber() + " is " + overdue
                                    + " days overdue. Confirm whether the folder is still held.", pendingNotifications);
                }
            } else if (folder.status() == FolderStatus.MISSING) {
                boolean sinceKnown = folder.missingSince() != null;
                if (!sinceKnown) {
                    folders.set(i, folder.withMissingSince(today));
                    changed++;
                }
                // Backfill a lost MISSING logEntry/notification: if a
                // previous pass persisted the folder transition but failed
                // before the logEntry or notification write, retry the
                // missing pieces here. LogEntries and notifications are
                // retried independently, and when the transition date was
                // itself just fabricated (sinceKnown == false) any existing
                // MISSING record counts, whatever its date.
                FolderRecord current = folders.get(i);
                LocalDate since = current.missingSince();
                if (since != null) {
                    String folderKey = current.folderNumber().toUpperCase(Locale.ROOT);
                    LocalDate txMax = missingTxMaxDate.get(folderKey);
                    LocalDate notifMax = missingNotifMaxDate.get(folderKey);
                    boolean hasLogEntry = txMax != null && (!sinceKnown || !txMax.isBefore(since));
                    boolean hasNotification = notifMax != null && (!sinceKnown || !notifMax.isBefore(since));
                    long overdue = overdueDays(current, today);
                    if (!hasLogEntry) {
                        pendingLogEntries.add(makeLogEntry("MISSING", current, "system",
                                current.borrower(), current.department(), current.runner(),
                                CirculationService.location(current), "missing",
                                "Automatically marked missing after " + overdue + " overdue days"));
                    }
                    if (!hasNotification) {
                        notifyStage(current, NotificationService.MISSING,
                                current.folderNumber() + " is now marked missing after " + overdue
                                        + " overdue days.", pendingNotifications);
                    }
                }
                if (folder.claimAt() != null && !folder.hasActiveClaim(now)) {
                    notifyStage(folder, NotificationService.CLAIM_EXPIRED,
                            "The claim for missing folder " + folder.folderNumber()
                                    + " expired. Please re-confirm whether you still have it.", pendingNotifications);
                }
            }
        }
        if (changed > 0) storage.writeList(Storage.FOLDERS, folders);
        if (!pendingLogEntries.isEmpty()) {
            List<LogEntry> logEntries = new ArrayList<>(existingLogEntries);
            logEntries.addAll(pendingLogEntries);
            storage.writeList(Storage.LOGS, logEntries);
            List<Map<String, String>> transactionEvents = new ArrayList<>();
            for (LogEntry logEntry : pendingLogEntries) {
                transactionEvents.add(Map.of(
                        "id", logEntry.id(),
                        "action", logEntry.action(),
                        "folderNumber", logEntry.folderNumber(),
                        "actor", logEntry.actor(),
                        "timestamp", logEntry.timestamp().toString(),
                        "note", logEntry.note()));
            }
            storage.appendEvents(transactionEvents);
        }
        notifications.sendAll(pendingNotifications);
        return changed;
    }

    /** Records or re-confirms a claim for a borrowed or missing folder. */
    public MissingView claim(Employee actor, String folderNumber, String claimantEmployeeId)
            throws IOException {
        synchronized (storage) {
            return claimLocked(actor, folderNumber, claimantEmployeeId);
        }
    }

    private MissingView claimLocked(Employee actor, String folderNumber, String claimantEmployeeId)
            throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.BORROWED && folder.status() != FolderStatus.MISSING) {
            throw new IllegalArgumentException("Only borrowed or missing folders can be claimed.");
        }
        Employee claimant = employeeById(claimantEmployeeId)
                .orElseThrow(() -> new IllegalArgumentException("Claimant employee was not found."));
        if (!claimant.active()) {
            throw new IllegalArgumentException("The claimant account is inactive.");
        }
        boolean self = staff.id().equals(claimant.id());
        if (!Roles.canHandleMissing(staff) && !self) {
            throw new SecurityException("Only reception, Records, or the claimant may record this claim.");
        }
        if (self && !Roles.canHandleMissing(staff)
                && !AuthorizationService.matchesEmployee(folder.borrower(), staff)
                && !AuthorizationService.matchesEmployee(folder.runner(), staff)) {
            throw new SecurityException("This folder is not held by your account.");
        }

        PolicyService.Policies policy = policies.loadOrDefaults();
        Instant now = clock.instant();
        Instant expires = now.plus(policy.claimValidityDays(), ChronoUnit.DAYS);
        FolderRecord claimed = folder.withClaim(claimant.id(), staff.username(), now, expires);
        archive.save(claimed);
        record("CLAIM", claimed, staff.username(), folder.borrower(), folder.department(), folder.runner(),
                CirculationService.location(folder), CirculationService.location(claimed),
                "Claim recorded for " + claimant.displayName() + " until " + expires);
        sendQuietly(claimant.id(), NotificationService.CLAIM_RECORDED, folder.folderNumber(),
                "Claim recorded for " + folder.folderNumber() + ". It stays valid until " + expires + ".");
        if (folder.status() == FolderStatus.MISSING) {
            notifyStaff(claimed, NotificationService.CLAIM_RECORDED,
                    "Missing folder " + claimed.folderNumber() + " was claimed by "
                            + claimant.displayName() + ". Verify and mark it found.");
        }
        try {
            return view(claimed);
        } catch (IOException | RuntimeException viewFailure) {
            // The claim is already persisted; a failed re-read for the
            // return view must not turn the successful claim into an error,
            // but the degraded view-only result must not be silent either.
            com.locaris.modules.Logs.error("Failed to re-read claimed folder "
                    + claimed.folderNumber() + "; returning locally built view", viewFailure);
            return view(claimed, policy, Map.of(), Map.of());
        }
    }

    /** Re-confirms the existing claimant without requiring the employee to be chosen again. */
    public MissingView reconfirmClaim(Employee actor, String folderNumber) throws IOException {
        synchronized (storage) {
            return reconfirmClaimLocked(actor, folderNumber);
        }
    }

    private MissingView reconfirmClaimLocked(Employee actor, String folderNumber) throws IOException {
        FolderRecord folder = folder(folderNumber);
        if (folder.claimByEmployeeId().isBlank()) {
            throw new IllegalArgumentException("This folder has no claim to re-confirm.");
        }
        return claim(actor, folderNumber, folder.claimByEmployeeId());
    }

    /** Reception, Records, or Admin returns a found folder to the shelf. */
    public FolderRecord markFound(Employee actor, String folderNumber) throws IOException {
        synchronized (storage) {
            return markFoundLocked(actor, folderNumber);
        }
    }

    private FolderRecord markFoundLocked(Employee actor, String folderNumber) throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        if (!Roles.canMarkFound(staff)) {
            throw new SecurityException("Only reception, Records, or an administrator may mark a folder found.");
        }
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.MISSING) {
            throw new IllegalArgumentException("Only a missing folder can be marked found.");
        }
        String previousClaimant = folder.claimByEmployeeId();
        FolderRecord cleared = folder.clearMissingLifecycle().clearReservation();
        FolderRecord found = cleared.withState(cleared.archived(), cleared.archiveBox(),
                FolderStatus.ON_SHELF, "", "", "", null, LocalDate.now(clock));
        archive.save(found);
        record("FOUND", found, staff.username(), "", "", "", CirculationService.location(folder),
                CirculationService.location(found), "Marked found and returned to shelf");
        if (!previousClaimant.isBlank()) {
            employeeById(previousClaimant).filter(Employee::active).ifPresent(employee -> sendQuietly(
                    employee.id(), NotificationService.FOUND, folderNumber,
                    "Missing folder " + folderNumber + " was marked found and returned to the shelf."));
        }
        notifyStaff(found, NotificationService.FOUND,
                "Missing folder " + folderNumber + " was marked found by " + staff.displayName() + ".");
        return found;
    }

    /** Records a folder that cannot be located as missing without waiting for the lifecycle. */
    public FolderRecord markMissing(Employee actor, String folderNumber) throws IOException {
        synchronized (storage) {
            return markMissingLocked(actor, folderNumber);
        }
    }

    private FolderRecord markMissingLocked(Employee actor, String folderNumber) throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        if (!Roles.canHandleMissing(staff)) {
            throw new SecurityException("Only reception, Records, a clerk, or an administrator may mark a folder missing.");
        }
        FolderRecord folder = folder(folderNumber);
        if (folder.status() == FolderStatus.MISSING) {
            throw new IllegalArgumentException("Folder " + folderNumber + " is already marked missing.");
        }
        if (folder.archived()) {
            throw new IllegalArgumentException(folder.folderNumber()
                    + " is archived. Restore it to its shelf before marking it missing.");
        }
        FolderRecord missingFolder = folder.clearClaim().clearReservation().withState(folder.archived(), folder.archiveBox(),
                FolderStatus.MISSING, folder.borrower(), folder.department(), folder.runner(), folder.dueDate(),
                LocalDate.now(clock)).withMissingSince(LocalDate.now(clock));
        archive.save(missingFolder);
        record("MISSING", missingFolder, staff.username(), folder.borrower(), folder.department(),
                folder.runner(), CirculationService.location(folder), "missing",
                "Manually marked missing by " + staff.displayName());
        notifyStaff(missingFolder, NotificationService.MISSING,
                "Folder " + folderNumber + " was manually marked missing by " + staff.displayName() + ".");
        return missingFolder;
    }

    /** Sends one in-app reminder per folder per policy cooldown to the chosen employee. */
    public LogEntry remind(Employee actor, String folderNumber, String recipientEmployeeId)
            throws IOException {
        synchronized (storage) {
            return remindLocked(actor, folderNumber, recipientEmployeeId);
        }
    }

    private LogEntry remindLocked(Employee actor, String folderNumber, String recipientEmployeeId)
            throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        if (!Roles.canHandleMissing(staff)) {
            throw new SecurityException("Only reception, Records, a clerk, or an administrator may send reminders.");
        }
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.BORROWED && folder.status() != FolderStatus.MISSING) {
            throw new IllegalArgumentException("Only borrowed or missing folders need reminders.");
        }
        Employee recipient = employeeById(recipientEmployeeId)
                .orElseThrow(() -> new IllegalArgumentException("Reminder recipient was not found."));
        if (!recipient.active()) {
            throw new IllegalArgumentException("The reminder recipient is inactive.");
        }
        PolicyService.Policies policy = policies.loadOrDefaults();
        Instant lastReminder = notifications.lastReminder(folder.folderNumber()).orElse(null);
        if (lastReminder != null
                && lastReminder.plusSeconds(policy.reminderCooldownHours() * 3600L).isAfter(clock.instant())) {
            throw new IllegalArgumentException("A reminder for " + folder.folderNumber()
                    + " was already sent within the last " + policy.reminderCooldownHours() + " hour(s).");
        }
        Notification sent = notifications.send(recipient.id(), NotificationService.REMINDER, folder.folderNumber(),
                "Reminder from " + staff.displayName() + ": " + folder.folderNumber()
                        + " is overdue. Return it or confirm that you still have it.");
        try {
            return record("REMINDER", folder, staff.username(), recipient.displayName(), folder.department(),
                    folder.runner(), CirculationService.location(folder), CirculationService.location(folder),
                    "In-app reminder sent to " + recipient.displayName());
        } catch (IOException | RuntimeException failure) {
            // Undo the just-sent reminder so neither the cooldown nor the
            // audit trail claims a delivery the recipient never recorded.
            try {
                notifications.delete(sent.id());
            } catch (Exception ignored) {
                // Best-effort compensation; the original failure surfaces.
            }
            throw failure;
        }
    }

    /** Resolves the borrower or runner name to an active employee account. */
    public Optional<Employee> recipientFor(FolderRecord folder, boolean runner) throws IOException {
        return findEmployeeByName(runner ? folder.runner() : folder.borrower());
    }

    public Optional<Employee> findEmployeeByName(String name) throws IOException {
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty()) return Optional.empty();
        // Shared resolver (ID -> username -> unambiguous display name):
        // borrower/runner text may be an employee ID, which the former
        // username/display-name-only lookup could not resolve.
        List<Employee> active = employees().stream().filter(Employee::active).toList();
        return AuthorizationService.resolveEmployee(active, normalized);
    }

    private void notifyStage(FolderRecord folder, String type, String message,
                             List<Notification> pendingNotifications) throws IOException {
        Map<String, Employee> recipients = new LinkedHashMap<>();
        addRecipient(recipients, folder.borrower());
        addRecipient(recipients, folder.runner());
        for (Employee employee : employees()) {
            if (!employee.active()) continue;
            String role = Roles.normalize(employee.role());
            if (Roles.RECEPTIONIST.equals(role) || Roles.RECORDS_OFFICER.equals(role) || Roles.isAdmin(employee)) {
                recipients.putIfAbsent(employee.id(), employee);
            }
        }
        for (Employee recipient : recipients.values()) {
            if (!notifications.sentToday(folder.folderNumber(), type, recipient.id())) {
                pendingNotifications.add(new Notification(UuidGenerator.generateV7().toString(),
                        recipient.id(), type, folder.folderNumber(), message, clock.instant(), null));
            }
        }
    }

    private void notifyStaff(FolderRecord folder, String type, String message) throws IOException {
        for (Employee employee : employees()) {
            if (employee.active() && (Roles.isRecordsOfficer(employee) || Roles.isAdmin(employee)
                    || Roles.RECEPTIONIST.equals(Roles.normalize(employee.role())))) {
                // Per-recipient dedupe: a copy sent to the claimant (or any
                // single person) must not suppress the staff notification.
                if (!notifications.sentToday(folder.folderNumber(), type, employee.id())) {
                    sendQuietly(employee.id(), type, folder.folderNumber(), message);
                }
            }
        }
    }

    private void addRecipient(Map<String, Employee> recipients, String name) throws IOException {
        findEmployeeByName(name).ifPresent(employee -> recipients.putIfAbsent(employee.id(), employee));
    }

    private void sendQuietly(String recipientId, String type, String folderNumber, String message) {
        try {
            notifications.send(recipientId, type, folderNumber, message);
        } catch (IOException failure) {
            // A failed notification must not undo the folder recovery, but
            // it must not vanish silently either.
            com.locaris.modules.Logs.error("Failed to send " + type + " notification to " + recipientId,
                    failure);
        }
    }

    private List<FolderRecord> folders() throws IOException {
        return new ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
    }

    private List<Employee> employees() throws IOException {
        return storage.readList(Storage.EMPLOYEES, Employee.class);
    }

    private Optional<Employee> employeeById(String employeeId) throws IOException {
        String id = employeeId == null ? "" : employeeId.trim();
        if (id.isEmpty()) return Optional.empty();
        return employees().stream().filter(employee -> employee.id().equals(id)).findFirst();
    }

    private FolderRecord folder(String folderNumber) throws IOException {
        return archive.findByNumber(Validation.required(folderNumber, "Folder number"))
                .orElseThrow(() -> new IllegalArgumentException("No folder with number " + folderNumber + "."));
    }

    private static long overdueDays(FolderRecord folder, LocalDate today) {
        if (folder.dueDate() == null) return 0;
        return Math.max(0, ChronoUnit.DAYS.between(folder.dueDate(), today));
    }

    /**
     * Audit appends must never fail a completed mutation (the record is
     * already persisted): log the loss and continue, mirroring
     * PolicyService's auditQuietly pattern.
     */
    private void appendAuditQuietly(java.util.Map<String, String> event) {
        try {
            storage.appendEvent(event);
        } catch (IOException | RuntimeException failure) {
            com.locaris.modules.Logs.error("Failed to append audit event " + event.get("action"), failure);
        }
    }

    private LogEntry makeLogEntry(String action, FolderRecord folder, String actor, String borrower,
                                        String department, String runner, String from, String to, String note) {
        return new LogEntry(UuidGenerator.generateV7().toString(), action,
                folder.folderNumber(), Validation.optional(actor), Validation.optional(borrower),
                Validation.optional(department), Validation.optional(runner), from, to, clock.instant(), note);
    }

    private LogEntry record(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws IOException {
        synchronized (storage) {
            return recordLocked(action, folder, actor, borrower, department, runner, from, to, note);
        }
    }

    private LogEntry recordLocked(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws IOException {
        LogEntry logEntry = makeLogEntry(action, folder, actor, borrower, department, runner, from, to, note);
        List<LogEntry> logEntries = new ArrayList<>(storage.readList(Storage.LOGS, LogEntry.class));
        logEntries.add(logEntry);
        storage.writeList(Storage.LOGS, logEntries);
        appendAuditQuietly(Map.of(
                "id", logEntry.id(),
                "action", logEntry.action(),
                "folderNumber", logEntry.folderNumber(),
                "actor", logEntry.actor(),
                "timestamp", logEntry.timestamp().toString(),
                "note", logEntry.note()));
        return logEntry;
    }
}
