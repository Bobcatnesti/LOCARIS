package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class ArchiveService {
    private static final int FALLBACK_INACTIVE_MONTHS = 6;

    private final RecordStore storage;
    private final PatientService patients;
    private final ShelfService shelves;
    private final AuthorizationService authorization;
    private final Clock clock;
    private final PolicyService policies;

    public ArchiveService(RecordStore storage, PatientService patients, ShelfService shelves) {
        this(storage, patients, shelves, Clock.systemDefaultZone(), null);
    }

    public ArchiveService(RecordStore storage, PatientService patients, ShelfService shelves, Clock clock) {
        this(storage, patients, shelves, clock, null);
    }

    /**
     * @param policies optional policy source; when absent the documented
     *                 six-month inactivity rule is used.
     */
    public ArchiveService(RecordStore storage, PatientService patients, ShelfService shelves, Clock clock,
                          PolicyService policies) {
        this.storage = storage;
        this.patients = patients;
        this.shelves = shelves;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.policies = policies;
    }

    private List<FolderRecord> cachedSorted;
    private String cachedStamp;

    public List<FolderRecord> list() throws java.io.IOException {
        synchronized (storage) {
            String stamp = storage.recordStamp(Storage.FOLDERS);
            if (stamp != null && stamp.equals(cachedStamp) && cachedSorted != null) {
                return new ArrayList<>(cachedSorted);
            }
            List<FolderRecord> sorted = storage.readList(Storage.FOLDERS, FolderRecord.class).stream()
                    .sorted(Comparator.comparing(FolderRecord::folderNumber, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            if (stamp != null) {
                cachedSorted = sorted;
                cachedStamp = stamp;
            }
            return new ArrayList<>(sorted);
        }
    }

    public Optional<FolderRecord> findByNumber(String number) throws java.io.IOException {
        if (number == null) {
            return Optional.empty();
        }
        return list().stream().filter(f -> f.folderNumber().equalsIgnoreCase(number.trim())).findFirst();
    }

    public Optional<Patient> patientFor(FolderRecord folder) throws java.io.IOException {
        return patients.findById(folder.patientId());
    }

    /** Configured inactivity window, defaulting to the documented six months. */
    public int inactiveMonths() throws java.io.IOException {
        if (policies == null) return FALLBACK_INACTIVE_MONTHS;
        return policies.load().archiveInactiveMonths();
    }

    /**
     * Folders eligible for long-term archiving: on the shelf, not archived, not
     * borrowed or missing, without a live reservation, and inactive for at
     * least the configured number of months.
     */
    public List<FolderRecord> candidates() throws java.io.IOException {
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock);
        int months = inactiveMonths();
        return list().stream()
                .filter(folder -> isCandidate(folder, now, today, months))
                .sorted(Comparator.comparing(FolderRecord::lastActivity,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(FolderRecord::folderNumber, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public boolean isCandidate(FolderRecord folder, Instant now) throws java.io.IOException {
        return isCandidate(folder, now, LocalDate.now(clock), inactiveMonths());
    }

    private boolean isCandidate(FolderRecord folder, Instant now, LocalDate today, int months) {
        if (folder == null || folder.archived()) return false;
        if (folder.status() != FolderStatus.ON_SHELF) return false;
        if (folder.hasActiveReservation(now)) return false;
        LocalDate activity = folder.lastActivity();
        if (activity == null) return false;
        LocalDate threshold = today.minusMonths(months);
        return !activity.isAfter(threshold);
    }

    /** Human-readable reason shown on the archive-candidate screen. */
    public String candidateReason(FolderRecord folder) {
        if (folder == null || folder.lastActivity() == null) return "No recorded activity";
        LocalDate today = LocalDate.now(clock);
        if (folder.lastActivity().isAfter(today)) {
            return "Last activity " + folder.lastActivity() + " (in the future)";
        }
        long months = ChronoUnit.MONTHS.between(folder.lastActivity(), today);
        return "Inactive " + months + " month" + (months == 1 ? "" : "s")
                + " (last activity " + folder.lastActivity() + ")";
    }

    /**
     * Records Officer or administrator batch approval. Folders that stopped
     * being eligible since the list was drawn are skipped rather than forcing
     * a newly borrowed or reserved folder into the archive.
     */
    public List<FolderRecord> approveCandidates(Employee actor, Collection<String> folderIds)
            throws java.io.IOException {
        synchronized (storage) {
            return approveCandidatesLocked(actor, folderIds);
        }
    }

    private List<FolderRecord> approveCandidatesLocked(Employee actor, Collection<String> folderIds)
            throws java.io.IOException {
        authorization.requireArchiveManager(actor == null ? null : actor.username());
        if (folderIds == null || folderIds.isEmpty()) return List.of();
        Instant now = clock.instant();
        List<FolderRecord> approved = new ArrayList<>();
        for (String folderId : new java.util.LinkedHashSet<>(folderIds)) {
            FolderRecord folder = list().stream()
                    .filter(candidate -> candidate.id().equals(folderId))
                    .findFirst().orElse(null);
            if (folder == null || !isCandidate(folder, now)) continue;
            FolderRecord archived = archive(folder, actor.username());
            approved.add(archived);
            appendAuditQuietly(Map.of(
                    "action", "ARCHIVE_APPROVED",
                    "folderNumber", archived.folderNumber(),
                    "actor", actor.username(),
                    "timestamp", clock.instant().toString()));
        }
        return approved;
    }

    public FolderRecord create(String patientId, String folderNumber, String shelfCode, String actor)
            throws java.io.IOException {
        return create(patientId, folderNumber, shelfCode, "", actor);
    }

    /** Creates a folder with an optional exact slot label inside the shelf. */
    public FolderRecord create(String patientId, String folderNumber, String shelfCode, String slotLabel,
                               String actor) throws java.io.IOException {
        synchronized (storage) {
            return createLocked(patientId, folderNumber, shelfCode, slotLabel, actor);
        }
    }

    private FolderRecord createLocked(String patientId, String folderNumber, String shelfCode, String slotLabel,
                                      String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        Patient patient = patients.findById(Validation.required(patientId, "Patient")).orElseThrow(
                () -> new IllegalArgumentException("Patient does not exist."));
        String number = Validation.required(folderNumber, "Folder number").toUpperCase(Locale.ROOT);
        List<FolderRecord> folders = new ArrayList<>(list());
        if (folders.stream().anyMatch(existing -> existing.folderNumber().equalsIgnoreCase(number))) {
            throw new IllegalArgumentException("Folder number " + number + " already exists.");
        }
        String shelf = Validation.required(shelfCode, "Shelf code").toUpperCase(Locale.ROOT);
        if (shelves.findByCode(shelf).isEmpty()) {
            throw new IllegalArgumentException("Shelf " + shelf + " does not exist.");
        }
        LocalDate today = LocalDate.now(clock);
        FolderRecord folder = new FolderRecord(UuidGenerator.generateV7().toString(), patient.id(), number, shelf,
                false, "", FolderStatus.ON_SHELF, "", "", "", null, today, clock.instant(),
                null, "", "", null, null, "", null, slotLabel);
        folders.add(folder);
        storage.writeList(Storage.FOLDERS, folders);
        audit("FOLDER_CREATED", staff, folder);
        return folder;
    }

    /**
     * Folder-manager edit of the descriptive fields only: folder number,
     * shelf code, and slot label. Status, borrower, archive flag, claim,
     * and reservation fields are preserved from the stored record —
     * circulation, missing, request, and archive services own those
     * transitions (the package-internal {@link #save} path).
     */
    public FolderRecord update(FolderRecord folder, String actor) throws java.io.IOException {
        synchronized (storage) {
            Employee staff = authorization.requireFolderManager(actor);
            FolderRecord existing = findStored(folder.id());
            FolderRecord merged = new FolderRecord(existing.id(), existing.patientId(),
                    folder.folderNumber(), folder.shelfCode(), existing.archived(), existing.archiveBox(),
                    existing.status(), existing.borrower(), existing.department(), existing.runner(),
                    existing.dueDate(), existing.lastActivity(), existing.createdAt(), existing.missingSince(),
                    existing.claimByEmployeeId(), existing.claimRecordedBy(), existing.claimAt(),
                    existing.claimExpiresAt(), existing.reservedForRequestId(), existing.reservedUntil(),
                    folder.slotLabel());
            FolderRecord saved = saveLocked(merged);
            audit("FOLDER_UPDATED", staff, saved);
            return saved;
        }
    }

    private FolderRecord findStored(String folderId) throws java.io.IOException {
        return list().stream()
                .filter(candidate -> candidate.id().equals(folderId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Folder no longer exists."));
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

    private void audit(String action, Employee actor, FolderRecord folder) throws java.io.IOException {
        appendAuditQuietly(Map.of(
                "action", action,
                "actor", actor.username(),
                "folderNumber", folder.folderNumber(),
                "timestamp", clock.instant().toString()));
    }

    /** Package-internal write used by circulation after its own authorization check. */
    FolderRecord save(FolderRecord folder) throws java.io.IOException {
        synchronized (storage) {
            return saveLocked(folder);
        }
    }

    private FolderRecord saveLocked(FolderRecord folder) throws java.io.IOException {
        String number = Validation.required(folder.folderNumber(), "Folder number")
                .toUpperCase(Locale.ROOT);
        String shelf = Validation.required(folder.shelfCode(), "Shelf code")
                .toUpperCase(Locale.ROOT);
        if (patients.findById(folder.patientId()).isEmpty()) {
            throw new IllegalArgumentException("Patient does not exist.");
        }
        FolderRecord normalized = (number.equals(folder.folderNumber()) && shelf.equals(folder.shelfCode()))
                ? folder
                : new FolderRecord(folder.id(), folder.patientId(), number, shelf, folder.archived(),
                        folder.archiveBox(), folder.status(), folder.borrower(), folder.department(),
                        folder.runner(), folder.dueDate(), folder.lastActivity(), folder.createdAt(),
                        folder.missingSince(), folder.claimByEmployeeId(), folder.claimRecordedBy(),
                        folder.claimAt(), folder.claimExpiresAt(), folder.reservedForRequestId(),
                        folder.reservedUntil(), folder.slotLabel());
        List<FolderRecord> folders = new ArrayList<>(list());
        int index = indexOf(folders, normalized.id());
        if (index < 0) throw new IllegalArgumentException("Folder no longer exists.");
        if (folders.stream().anyMatch(existing -> !existing.id().equals(normalized.id())
                && existing.folderNumber().trim().equalsIgnoreCase(number))) {
            throw new IllegalArgumentException("Folder number " + number + " already exists.");
        }
        if (!normalized.archived() && shelves.findByCode(shelf).isEmpty()) {
            throw new IllegalArgumentException("Shelf " + shelf + " does not exist.");
        }
        // Requests are keyed by folder-number string, so renaming would
        // orphan active requests (next refresh would mark them unavailable
        // while their holder fields could stall the folder). Guard the
        // rename here, in the save funnel used by update(), before any write.
        String existingNumber = folders.get(index).folderNumber();
        if (!existingNumber.equalsIgnoreCase(number)) {
            boolean hasActiveRequests = storage.readList(Storage.REQUESTS, FolderRequest.class).stream()
                    .filter(FolderRequest::active)
                    .anyMatch(request -> request.folderNumber().equalsIgnoreCase(existingNumber));
            if (hasActiveRequests) {
                throw new IllegalArgumentException("Cannot rename folder " + existingNumber + " to " + number
                        + " while it has active requests; those active requests must be cancelled or completed first.");
            }
        }
        folders.set(index, normalized);
        storage.writeList(Storage.FOLDERS, folders);
        return normalized;
    }

    public void delete(String folderId, String actor) throws java.io.IOException {
        synchronized (storage) {
            Employee staff = authorization.requireFolderManager(actor);
            List<FolderRecord> folders = new ArrayList<>(list());
            FolderRecord folder = folders.stream().filter(f -> f.id().equals(folderId)).findFirst().orElse(null);
            if (folder == null) return;
            if (folder.status() == FolderStatus.BORROWED) {
                throw new IllegalArgumentException("Return the folder before deleting it.");
            }
            if (folder.status() == FolderStatus.MISSING) {
                throw new IllegalArgumentException("Mark the folder found before deleting it.");
            }
            if (folder.hasActiveReservation(clock.instant())) {
                throw new IllegalArgumentException("Release the reservation before deleting this folder.");
            }
            folders.remove(folder);
            storage.writeList(Storage.FOLDERS, folders);
            audit("FOLDER_DELETED", staff, folder);
        }
    }

    public FolderRecord archive(FolderRecord folder, String actor) throws java.io.IOException {
        synchronized (storage) {
            Employee staff = authorization.requireArchiveManager(actor);
            FolderRecord fresh = findStored(folder.id());
            if (fresh.status() != FolderStatus.ON_SHELF) {
                throw new IllegalArgumentException("Return the folder before archiving it.");
            }
            if (fresh.hasActiveReservation(clock.instant())) {
                throw new IllegalArgumentException("Release the reservation before archiving this folder.");
            }
            if (fresh.archived()) return fresh;
            FolderRecord saved = saveLocked(fresh.withState(true, "ARC-01", fresh.status(), fresh.borrower(),
                    fresh.department(), fresh.runner(), fresh.dueDate(), LocalDate.now(clock)));
            audit("FOLDER_ARCHIVED", staff, saved);
            return saved;
        }
    }

    public FolderRecord restore(FolderRecord folder, String actor) throws java.io.IOException {
        synchronized (storage) {
            Employee staff = authorization.requireArchiveManager(actor);
            FolderRecord fresh = findStored(folder.id());
            if (!fresh.archived()) return fresh;
            if (shelves.findByCode(fresh.shelfCode()).isEmpty()) {
                throw new IllegalArgumentException("Original shelf " + fresh.shelfCode() + " no longer exists.");
            }
            FolderRecord saved = saveLocked(fresh.withState(false, "", fresh.status(), fresh.borrower(),
                    fresh.department(), fresh.runner(), fresh.dueDate(), LocalDate.now(clock)));
            audit("FOLDER_RESTORED", staff, saved);
            return saved;
        }
    }

    private static int indexOf(List<FolderRecord> folders, String id) {
        for (int i = 0; i < folders.size(); i++) if (folders.get(i).id().equals(id)) return i;
        return -1;
    }
}
