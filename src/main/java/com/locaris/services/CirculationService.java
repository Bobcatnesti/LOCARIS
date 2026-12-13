package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.LogEntry;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class CirculationService {
    /** Optional queue integration, wired after both services are constructed. */
    public interface RequestHook {
        FolderRecord beforeCheckout(FolderRecord folder, String borrower, String actorUsername)
                throws java.io.IOException;

        void afterCheckout(FolderRecord folder, String borrower) throws java.io.IOException;

        void afterReturn(FolderRecord folder) throws java.io.IOException;
    }

    private final RecordStore storage;
    private final ArchiveService archive;
    private final AuthorizationService authorization;
    private final Clock clock;
    private final PolicyService policies;
    private RequestHook requestHook;

    public CirculationService(RecordStore storage, ArchiveService archive) {
        this(storage, archive, Clock.systemDefaultZone(), null);
    }

    public CirculationService(RecordStore storage, ArchiveService archive, Clock clock) {
        this(storage, archive, clock, null);
    }

    public CirculationService(RecordStore storage, ArchiveService archive, Clock clock, PolicyService policies) {
        this.storage = storage;
        this.archive = archive;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.policies = policies;
    }

    public void setRequestHook(RequestHook requestHook) {
        this.requestHook = requestHook;
    }

    public FolderRecord checkout(String folderNumber, String borrower, String department, String runner,
                                 LocalDate dueDate, String actor) throws java.io.IOException {
        synchronized (storage) {
            return checkoutLocked(folderNumber, borrower, department, runner, dueDate, actor);
        }
    }

    private FolderRecord checkoutLocked(String folderNumber, String borrower, String department, String runner,
                                 LocalDate dueDate, String actor) throws java.io.IOException {
        Employee staff = authorization.requireCheckout(actor);
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.ON_SHELF) {
            throw new IllegalArgumentException(folder.folderNumber() + " is " + folder.status().name().toLowerCase()
                    + ". Return it first.");
        }
        if (folder.archived()) {
            throw new IllegalArgumentException(folder.folderNumber()
                    + " is archived. Restore it to its shelf before checking it out.");
        }
        String who = Validation.required(borrower, "Borrower");
        String dept = Validation.required(department, "Ward / department");
        requireBorrowerEligible(who);
        // D9: clinical actors (Doctor/Nurse) take custody only for
        // themselves; records/reception staff may check out on behalf.
        if (Roles.requiresVerification(staff.role())
                && !AuthorizationService.matchesEmployee(who, staff)) {
            throw new SecurityException(
                    "Clinical staff may only check out a folder to themselves.");
        }
        if (requestHook != null) requestHook.beforeCheckout(folder, who, actor);
        LocalDate due = dueDate == null
                ? LocalDate.now(clock).plusDays(policies == null ? 3 : policies.loadOrDefaults().loanDays())
                : dueDate;
        FolderRecord updated = folder.clearMissingLifecycle().clearReservation().withState(folder.archived(), folder.archiveBox(),
                FolderStatus.BORROWED, who, dept, Validation.optional(runner), due, LocalDate.now(clock));
        archive.save(updated);
        record("CHECKOUT", updated, actor, who, dept, runner,
                location(folder), "borrowed", "Checked out until " + due);
        if (requestHook != null) requestHook.afterCheckout(updated, who);
        return updated;
    }

    public FolderRecord returnFolder(String folderNumber, String returnedBy, String actor) throws java.io.IOException {
        synchronized (storage) {
            return returnLocked(folderNumber, returnedBy, actor);
        }
    }

    private FolderRecord returnLocked(String folderNumber, String returnedBy, String actor) throws java.io.IOException {
        Employee staff = authorization.requireCheckout(actor);
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.BORROWED) {
            throw new IllegalArgumentException(folder.folderNumber() + " is not checked out.");
        }
        requireClinicalOwnBorrow(staff, folder, "return");
        String by = Validation.optional(returnedBy);
        FolderRecord updated = folder.clearMissingLifecycle().clearReservation().withState(folder.archived(), folder.archiveBox(),
                FolderStatus.ON_SHELF, "", "", "", null, LocalDate.now(clock));
        archive.save(updated);
        record("RETURN", updated, actor, by, "", "", location(folder), location(updated),
                "Returned by " + (by.isBlank() ? "unspecified" : by));
        if (requestHook != null) requestHook.afterReturn(updated);
        return updated;
    }

    public FolderRecord transfer(String folderNumber, String fromDepartment, String toDepartment,
                                 String runner, String actor) throws java.io.IOException {
        synchronized (storage) {
            return transferLocked(folderNumber, fromDepartment, toDepartment, runner, actor);
        }
    }

    private FolderRecord transferLocked(String folderNumber, String fromDepartment, String toDepartment,
                                 String runner, String actor) throws java.io.IOException {
        Employee staff = authorization.requireCheckout(actor);
        FolderRecord folder = folder(folderNumber);
        if (folder.status() != FolderStatus.BORROWED) {
            throw new IllegalArgumentException(folder.folderNumber() + " is not checked out.");
        }
        requireClinicalOwnBorrow(staff, folder, "transfer");
        String destination = Validation.required(toDepartment, "Destination ward");
        String from = Validation.optional(fromDepartment);
        if (!from.isBlank() && !from.equalsIgnoreCase(Validation.optional(folder.department()))) {
            throw new IllegalArgumentException(folder.folderNumber() + " is currently in "
                    + folder.department() + ", not " + from + ".");
        }
        String nextRunner = Validation.optional(runner);
        FolderRecord updated = folder.withState(folder.archived(), folder.archiveBox(), folder.status(),
                folder.borrower(), destination, nextRunner.isBlank() ? folder.runner() : nextRunner,
                folder.dueDate(), LocalDate.now(clock));
        archive.save(updated);
        // The audit origin is always the folder's actual department; a
        // caller-supplied fromDepartment, when given, must match it (above).
        record("TRANSFER", updated, actor, folder.borrower(), destination, updated.runner(),
                folder.department(), destination,
                "Ward transfer: " + folder.department() + " -> " + destination);
        return updated;
    }

    public FolderRecord markMissing(String folderNumber, String actor) throws java.io.IOException {
        synchronized (storage) {
            return markMissingLocked(folderNumber, actor);
        }
    }

    private FolderRecord markMissingLocked(String folderNumber, String actor) throws java.io.IOException {
        authorization.requireMissingHandler(actor);
        FolderRecord folder = folder(folderNumber);
        if (folder.status() == FolderStatus.MISSING) {
            throw new IllegalArgumentException("Folder " + folder.folderNumber() + " is already marked missing.");
        }
        if (folder.archived()) {
            throw new IllegalArgumentException(folder.folderNumber()
                    + " is archived. Restore it to its shelf before marking it missing.");
        }
        // Borrowed folders may also be marked missing (e.g. reported lost by
        // the borrower); holder/runner/due date are preserved so the missing
        // dashboard still shows who had the folder, matching MissingService.
        FolderRecord updated = folder.clearClaim().clearReservation().withState(folder.archived(), folder.archiveBox(),
                FolderStatus.MISSING, folder.borrower(), folder.department(), folder.runner(), folder.dueDate(),
                LocalDate.now(clock)).withMissingSince(LocalDate.now(clock));
        archive.save(updated);
        record("MISSING", updated, actor, folder.borrower(), folder.department(), folder.runner(),
                location(folder), "missing", "Marked missing");
        return updated;
    }

    public LogEntry archiveEvent(FolderRecord before, FolderRecord after, String actor) throws java.io.IOException {
        // Authorization check + audit append are one compound under the
        // storage monitor (record() re-enters it) so no interleaving
        // mutation can slip between the check and the recorded event.
        synchronized (storage) {
            authorization.requireArchiveManager(actor);
            return record("ARCHIVE", after, actor, "", "", "", location(before), location(after),
                    "Moved to long-term storage");
        }
    }

    public LogEntry restoreEvent(FolderRecord before, FolderRecord after, String actor) throws java.io.IOException {
        synchronized (storage) {
            authorization.requireArchiveManager(actor);
            return record("RESTORE", after, actor, "", "", "", location(before), location(after),
                    "Restored to shelf");
        }
    }

    /** D9: Doctor/Nurse actors may return/transfer only their own borrows. */
    private static void requireClinicalOwnBorrow(Employee staff, FolderRecord folder, String action) {
        if (Roles.requiresVerification(staff.role())
                && !AuthorizationService.matchesEmployee(folder.borrower(), staff)) {
            throw new SecurityException(
                    "Clinical staff may only " + action + " folders checked out to themselves.");
        }
    }

    /**
     * Logs scoped for display (D10), newest first: clinical actors see
     * only entries where they are actor, borrower, or runner; other
     * roles see the full folder-activity history.
     */
    public List<LogEntry> logEntriesFor(Employee actor) throws java.io.IOException {
        synchronized (storage) {
            List<LogEntry> entries = new ArrayList<>(
                    storage.readList(Storage.LOGS, LogEntry.class));
            entries.sort(java.util.Comparator.comparing(LogEntry::timestamp,
                    java.util.Comparator.nullsLast(
                            java.util.Comparator.<java.time.Instant>reverseOrder())));
            if (actor == null) {
                // Fail closed: no actor, no entries (internal callers
                // read Storage.LOGS directly when they truly need all).
                return List.of();
            }
            if (!Roles.requiresVerification(actor.role())) {
                return entries;
            }
            String username = actor.username();
            return entries.stream()
                    .filter(entry -> username.equalsIgnoreCase(entry.actor())
                            || AuthorizationService.matchesEmployee(entry.borrower(), actor)
                            || AuthorizationService.matchesEmployee(entry.runner(), actor))
                    .toList();
        }
    }

    /**
     * When the borrower text resolves to a known account (by employee ID,
     * username, or display name), that account must be eligible to hold
     * custody — active, known role, and verified when clinical. Unknown
     * free-text names keep the legacy behavior.
     */
    private void requireBorrowerEligible(String borrower) throws java.io.IOException {
        Employee resolved = AuthorizationService.resolveEmployee(
                storage.readList(Storage.EMPLOYEES, Employee.class), borrower).orElse(null);
        if (resolved != null && !Roles.canCheckout(resolved)) {
            throw new SecurityException("Borrower account " + resolved.username()
                    + " is not eligible to take custody of folders.");
        }
    }

    private FolderRecord folder(String folderNumber) throws java.io.IOException {
        return archive.findByNumber(Validation.required(folderNumber, "Folder number"))
                .orElseThrow(() -> new IllegalArgumentException("No folder with number " + folderNumber + "."));
    }

    private LogEntry record(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws java.io.IOException {
        synchronized (storage) {
            return recordLocked(action, folder, actor, borrower, department, runner, from, to, note);
        }
    }

    /**
     * Audit appends must never fail a completed mutation (the record is
     * already persisted): log the loss and continue, mirroring
     * PolicyService's auditQuietly pattern.
     */
    private void appendAuditQuietly(java.util.Map<String, String> event) {
        try {
            storage.appendEvent(event);
        } catch (java.io.IOException | RuntimeException failure) {
            Logs.error("Failed to append audit event " + event.get("action"), failure);
        }
    }

    private LogEntry recordLocked(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws java.io.IOException {
        LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), action,
                folder.folderNumber(), Validation.optional(actor), Validation.optional(borrower),
                Validation.optional(department), Validation.optional(runner), from, to, Instant.now(clock), note);
        List<LogEntry> logEntries = new ArrayList<>(storage.readList(Storage.LOGS, LogEntry.class));
        logEntries.add(logEntry);
        storage.writeList(Storage.LOGS, logEntries);
        appendAuditQuietly(java.util.Map.of(
                "id", logEntry.id(),
                "action", logEntry.action(),
                "folderNumber", logEntry.folderNumber(),
                "actor", logEntry.actor(),
                "timestamp", logEntry.timestamp().toString(),
                "note", logEntry.note()));
        return logEntry;
    }

    public static String location(FolderRecord folder) {
        if (folder.archived()) return "archive " + folder.archiveBox() + " *";
        String location = "shelf " + folder.shelfCode();
        if (folder.slotLabel() != null && !folder.slotLabel().isBlank()) {
            location += " slot " + folder.slotLabel();
        }
        return location;
    }
}
