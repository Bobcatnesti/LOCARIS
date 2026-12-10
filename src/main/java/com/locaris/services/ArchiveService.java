package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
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

    public List<FolderRecord> list() throws java.io.IOException {
        return storage.readList(Storage.FOLDERS, FolderRecord.class).stream()
                .sorted(Comparator.comparing(FolderRecord::folderNumber, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public Optional<FolderRecord> findByNumber(String number) throws java.io.IOException {
        return list().stream().filter(f -> f.folderNumber().equalsIgnoreCase(number.trim())).findFirst();
    }

    public Optional<Patient> patientFor(FolderRecord folder) throws java.io.IOException {
        return patients.findById(folder.patientId());
    }

    /** Configured inactivity window, defaulting to the documented six months. */
    public int inactiveMonths() {
        if (policies == null) return FALLBACK_INACTIVE_MONTHS;
        return policies.loadOrDefaults().archiveInactiveMonths();
    }

    /**
     * Folders eligible for long-term archiving: on the shelf, not archived, not
     * borrowed or missing, without a live reservation, and inactive for at
     * least the configured number of months.
     */
    public List<FolderRecord> candidates() throws java.io.IOException {
        Instant now = clock.instant();
        return list().stream()
                .filter(folder -> isCandidate(folder, now))
                .sorted(Comparator.comparing(FolderRecord::lastActivity,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(FolderRecord::folderNumber, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public boolean isCandidate(FolderRecord folder, Instant now) {
        if (folder == null || folder.archived()) return false;
        if (folder.status() != FolderStatus.ON_SHELF) return false;
        if (folder.hasActiveReservation(now)) return false;
        LocalDate activity = folder.lastActivity();
        if (activity == null) return false;
        LocalDate threshold = LocalDate.now(clock).minusMonths(inactiveMonths());
        return !activity.isAfter(threshold);
    }

    /** Human-readable reason shown on the archive-candidate screen. */
    public String candidateReason(FolderRecord folder) {
        if (folder.lastActivity() == null) return "No recorded activity";
        long months = ChronoUnit.MONTHS.between(folder.lastActivity(), LocalDate.now(clock));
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
            storage.appendEvent(Map.of(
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
        authorization.requireFolderManager(actor);
        Patient patient = patients.findById(Validation.required(patientId, "Patient")).orElseThrow(
                () -> new IllegalArgumentException("Patient does not exist."));
        String number = Validation.required(folderNumber, "Folder number").toUpperCase();
        List<FolderRecord> folders = new ArrayList<>(list());
        if (folders.stream().anyMatch(existing -> existing.folderNumber().equalsIgnoreCase(number))) {
            throw new IllegalArgumentException("Folder number " + number + " already exists.");
        }
        String shelf = Validation.required(shelfCode, "Shelf code").toUpperCase();
        if (shelves.findByCode(shelf).isEmpty()) {
            throw new IllegalArgumentException("Shelf " + shelf + " does not exist.");
        }
        LocalDate today = LocalDate.now(clock);
        FolderRecord folder = new FolderRecord(UuidGenerator.generateV7().toString(), patient.id(), number, shelf,
                false, "", FolderStatus.ON_SHELF, "", "", "", null, today, clock.instant(),
                null, "", "", null, null, "", null, slotLabel);
        folders.add(folder);
        storage.writeList(Storage.FOLDERS, folders);
        return folder;
    }

    public FolderRecord update(FolderRecord folder, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        return save(folder);
    }

    /** Package-internal write used by circulation after its own authorization check. */
    FolderRecord save(FolderRecord folder) throws java.io.IOException {
        synchronized (storage) {
            return saveLocked(folder);
        }
    }

    private FolderRecord saveLocked(FolderRecord folder) throws java.io.IOException {
        Validation.required(folder.folderNumber(), "Folder number");
        List<FolderRecord> folders = new ArrayList<>(list());
        int index = indexOf(folders, folder.id());
        if (index < 0) throw new IllegalArgumentException("Folder no longer exists.");
        if (folders.stream().anyMatch(existing -> !existing.id().equals(folder.id())
                && existing.folderNumber().equalsIgnoreCase(folder.folderNumber()))) {
            throw new IllegalArgumentException("Folder number " + folder.folderNumber() + " already exists.");
        }
        if (!folder.archived() && shelves.findByCode(folder.shelfCode()).isEmpty()) {
            throw new IllegalArgumentException("Shelf " + folder.shelfCode() + " does not exist.");
        }
        folders.set(index, folder);
        storage.writeList(Storage.FOLDERS, folders);
        return folder;
    }

    public void delete(String folderId, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        List<FolderRecord> folders = new ArrayList<>(list());
        FolderRecord folder = folders.stream().filter(f -> f.id().equals(folderId)).findFirst().orElse(null);
        if (folder == null) return;
        if (folder.status() == FolderStatus.BORROWED) {
            throw new IllegalArgumentException("Return the folder before deleting it.");
        }
        folders.remove(folder);
        storage.writeList(Storage.FOLDERS, folders);
    }

    public FolderRecord archive(FolderRecord folder, String actor) throws java.io.IOException {
        authorization.requireArchiveManager(actor);
        if (folder.status() != FolderStatus.ON_SHELF) {
            throw new IllegalArgumentException("Return the folder before archiving it.");
        }
        if (folder.hasActiveReservation(clock.instant())) {
            throw new IllegalArgumentException("Release the reservation before archiving this folder.");
        }
        if (folder.archived()) return folder;
        return save(folder.withState(true, "ARC-01", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now(clock)));
    }

    public FolderRecord restore(FolderRecord folder, String actor) throws java.io.IOException {
        authorization.requireArchiveManager(actor);
        if (!folder.archived()) return folder;
        if (shelves.findByCode(folder.shelfCode()).isEmpty()) {
            throw new IllegalArgumentException("Original shelf " + folder.shelfCode() + " no longer exists.");
        }
        return save(folder.withState(false, "", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now(clock)));
    }

    private static int indexOf(List<FolderRecord> folders, String id) {
        for (int i = 0; i < folders.size(); i++) if (folders.get(i).id().equals(id)) return i;
        return -1;
    }
}
