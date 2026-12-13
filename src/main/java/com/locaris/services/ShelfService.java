package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Shelf;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class ShelfService {
    public enum CapacityStatus { AVAILABLE, CROWDED, FULL, OVER_CAPACITY }

    public record ShelfView(Shelf shelf, int occupied, CapacityStatus status) {
    }

    private final RecordStore storage;
    private final AuthorizationService authorization;
    private final Clock clock;

    public ShelfService(RecordStore storage) {
        this(storage, Clock.systemDefaultZone());
    }

    public ShelfService(RecordStore storage, Clock clock) {
        this.storage = storage;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public List<Shelf> list() throws java.io.IOException {
        return storage.readList(Storage.SHELVES, Shelf.class).stream()
                .sorted(Comparator.comparing(Shelf::code, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<ShelfView> views() throws java.io.IOException {
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        // Single pass over the folders instead of one stream per shelf.
        Map<String, Integer> occupiedByCode = new java.util.HashMap<>();
        for (FolderRecord folder : folders) {
            if (!folder.archived() && folder.status() == FolderStatus.ON_SHELF) {
                occupiedByCode.merge(folder.shelfCode().toUpperCase(Locale.ROOT), 1, Integer::sum);
            }
        }
        List<ShelfView> result = new ArrayList<>();
        for (Shelf shelf : list()) {
            int occupied = occupiedByCode.getOrDefault(shelf.code().toUpperCase(Locale.ROOT), 0);
            result.add(new ShelfView(shelf, occupied, status(shelf, occupied)));
        }
        return result;
    }

    public Optional<Shelf> findByCode(String code) throws java.io.IOException {
        if (code == null) {
            return Optional.empty();
        }
        return list().stream().filter(s -> s.code().equalsIgnoreCase(code.trim())).findFirst();
    }

    public Shelf create(String code, int crampedAt, int fullAt, String actor) throws java.io.IOException {
        synchronized (storage) {
            return createLocked(code, crampedAt, fullAt, actor);
        }
    }

    private Shelf createLocked(String code, int crampedAt, int fullAt, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        String normalizedCode = Validation.required(code, "Shelf code").toUpperCase(Locale.ROOT);
        validateThresholds(crampedAt, fullAt);
        if (findByCode(normalizedCode).isPresent()) {
            throw new IllegalArgumentException("Shelf " + normalizedCode + " already exists.");
        }
        Shelf shelf = new Shelf(UuidGenerator.generateV7().toString(), normalizedCode, crampedAt, fullAt, Instant.now(clock));
        List<Shelf> shelves = new ArrayList<>(list());
        shelves.add(shelf);
        storage.writeList(Storage.SHELVES, shelves);
        audit("SHELF_CREATED", staff, shelf);
        return shelf;
    }

    public Shelf update(Shelf shelf, String actor) throws java.io.IOException {
        synchronized (storage) {
            return updateLocked(shelf, actor);
        }
    }

    private Shelf updateLocked(Shelf shelf, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        validateThresholds(shelf.crampedAt(), shelf.fullAt());
        String code = Validation.required(shelf.code(), "Shelf code").toUpperCase(Locale.ROOT);
        List<Shelf> shelves = new ArrayList<>(list());
        int index = indexOf(shelves, shelf.id());
        if (index < 0) {
            throw new IllegalArgumentException("Shelf no longer exists.");
        }
        if (shelves.stream().anyMatch(existing -> !existing.id().equals(shelf.id())
                && existing.code().trim().equalsIgnoreCase(code))) {
            throw new IllegalArgumentException("Shelf " + code + " already exists.");
        }
        Shelf existing = shelves.get(index);
        // Folders reference shelves by code string; renaming would orphan
        // them (the TUI already forbids this — the service must too).
        if (!code.equalsIgnoreCase(existing.code())) {
            throw new IllegalArgumentException(
                    "Shelf code cannot be changed; create a new shelf and move folders first.");
        }
        Shelf stored = new Shelf(existing.id(), code, shelf.crampedAt(), shelf.fullAt(), existing.createdAt());
        shelves.set(index, stored);
        storage.writeList(Storage.SHELVES, shelves);
        audit("SHELF_UPDATED", staff, stored);
        return stored;
    }

    public void delete(String shelfId, String actor) throws java.io.IOException {
        synchronized (storage) {
            deleteLocked(shelfId, actor);
        }
    }

    private void deleteLocked(String shelfId, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        List<Shelf> shelves = new ArrayList<>(list());
        Shelf shelf = shelves.stream().filter(s -> s.id().equals(shelfId)).findFirst().orElse(null);
        if (shelf == null) {
            return;
        }
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        if (folders.stream().anyMatch(f -> shelf.code().equalsIgnoreCase(f.shelfCode()))) {
            throw new IllegalArgumentException("Shelf is still referenced by folder records.");
        }
        shelves.remove(shelf);
        storage.writeList(Storage.SHELVES, shelves);
        audit("SHELF_DELETED", staff, shelf);
    }

    private void audit(String action, Employee actor, Shelf shelf) throws java.io.IOException {
        try {
            storage.appendEvent(Map.of(
                    "action", action,
                    "actor", actor.username(),
                    "shelfCode", shelf.code(),
                    "timestamp", Instant.now(clock).toString()));
        } catch (java.io.IOException | RuntimeException failure) {
            Logs.error("Failed to audit " + action + " for shelf " + shelf.code(), failure);
        }
    }

    public CapacityStatus status(Shelf shelf, int occupied) {
        if (occupied < shelf.crampedAt()) return CapacityStatus.AVAILABLE;
        if (occupied < shelf.fullAt()) return CapacityStatus.CROWDED;
        if (occupied == shelf.fullAt()) return CapacityStatus.FULL;
        return CapacityStatus.OVER_CAPACITY;
    }

    private static void validateThresholds(int crampedAt, int fullAt) {
        if (crampedAt < 1 || fullAt <= crampedAt) {
            throw new IllegalArgumentException("Cramped threshold must be at least 1 and lower than Full.");
        }
    }

    private static int indexOf(List<Shelf> shelves, String id) {
        for (int i = 0; i < shelves.size(); i++) {
            if (shelves.get(i).id().equals(id)) return i;
        }
        return -1;
    }
}
