package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public final class ArchiveService {
    private final RecordStore storage;
    private final PatientService patients;
    private final ShelfService shelves;
    private final AuthorizationService authorization;

    public ArchiveService(RecordStore storage, PatientService patients, ShelfService shelves) {
        this.storage = storage;
        this.patients = patients;
        this.shelves = shelves;
        this.authorization = new AuthorizationService(storage);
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

    public FolderRecord create(String patientId, String folderNumber, String shelfCode, String actor)
            throws java.io.IOException {
        authorization.requireFolderManager(actor);
        Patient patient = patients.findById(Validation.required(patientId, "Patient")).orElseThrow(
                () -> new IllegalArgumentException("Patient does not exist."));
        String number = Validation.required(folderNumber, "Folder number").toUpperCase();
        if (findByNumber(number).isPresent()) {
            throw new IllegalArgumentException("Folder number " + number + " already exists.");
        }
        String shelf = Validation.required(shelfCode, "Shelf code").toUpperCase();
        if (shelves.findByCode(shelf).isEmpty()) {
            throw new IllegalArgumentException("Shelf " + shelf + " does not exist.");
        }
        FolderRecord folder = new FolderRecord(UuidGenerator.generateV7().toString(), patient.id(), number, shelf,
                false, "", FolderStatus.ON_SHELF, "", "", "", null, LocalDate.now(), Instant.now(),
                null, "", "", null, null, "", null);
        List<FolderRecord> folders = new ArrayList<>(list());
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
        if (folder.archived()) return folder;
        return save(folder.withState(true, "ARC-01", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now()));
    }

    public FolderRecord restore(FolderRecord folder, String actor) throws java.io.IOException {
        authorization.requireArchiveManager(actor);
        if (!folder.archived()) return folder;
        if (shelves.findByCode(folder.shelfCode()).isEmpty()) {
            throw new IllegalArgumentException("Original shelf " + folder.shelfCode() + " no longer exists.");
        }
        return save(folder.withState(false, "", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now()));
    }

    private static int indexOf(List<FolderRecord> folders, String id) {
        for (int i = 0; i < folders.size(); i++) if (folders.get(i).id().equals(id)) return i;
        return -1;
    }
}
