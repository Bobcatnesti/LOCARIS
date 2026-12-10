package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Shelf;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
        List<ShelfView> result = new ArrayList<>();
        for (Shelf shelf : list()) {
            int occupied = (int) folders.stream()
                    .filter(f -> !f.archived() && f.status() == FolderStatus.ON_SHELF)
                    .filter(f -> shelf.code().equalsIgnoreCase(f.shelfCode()))
                    .count();
            result.add(new ShelfView(shelf, occupied, status(shelf, occupied)));
        }
        return result;
    }

    public Optional<Shelf> findByCode(String code) throws java.io.IOException {
        return list().stream().filter(s -> s.code().equalsIgnoreCase(code.trim())).findFirst();
    }

    public Shelf create(String code, int crampedAt, int fullAt, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        String normalizedCode = Validation.required(code, "Shelf code").toUpperCase();
        validateThresholds(crampedAt, fullAt);
        if (findByCode(normalizedCode).isPresent()) {
            throw new IllegalArgumentException("Shelf " + normalizedCode + " already exists.");
        }
        Shelf shelf = new Shelf(UuidGenerator.generateV7().toString(), normalizedCode, crampedAt, fullAt, Instant.now(clock));
        List<Shelf> shelves = new ArrayList<>(list());
        shelves.add(shelf);
        storage.writeList(Storage.SHELVES, shelves);
        return shelf;
    }

    public Shelf update(Shelf shelf, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        validateThresholds(shelf.crampedAt(), shelf.fullAt());
        List<Shelf> shelves = new ArrayList<>(list());
        int index = indexOf(shelves, shelf.id());
        if (index < 0) {
            throw new IllegalArgumentException("Shelf no longer exists.");
        }
        shelves.set(index, shelf);
        storage.writeList(Storage.SHELVES, shelves);
        return shelf;
    }

    public void delete(String shelfId, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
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
    }

    public CapacityStatus status(Shelf shelf, int occupied) {
        if (occupied < shelf.crampedAt()) return CapacityStatus.AVAILABLE;
        if (occupied < shelf.fullAt()) return CapacityStatus.CROWDED;
        if (occupied == shelf.fullAt()) return CapacityStatus.FULL;
        return CapacityStatus.OVER_CAPACITY;
    }

    private static void validateThresholds(int crampedAt, int fullAt) {
        if (crampedAt < 1 || fullAt <= crampedAt) {
            throw new IllegalArgumentException("Crowded threshold must be at least 1 and lower than Full.");
        }
    }

    private static int indexOf(List<Shelf> shelves, String id) {
        for (int i = 0; i < shelves.size(); i++) {
            if (shelves.get(i).id().equals(id)) return i;
        }
        return -1;
    }
}
