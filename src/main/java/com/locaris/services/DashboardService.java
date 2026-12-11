package com.locaris.services;

import com.locaris.models.DashboardStats;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

public final class DashboardService {
    private final RecordStore storage;
    private final ShelfService shelves;
    private final PolicyService policies;
    private final ArchiveService archive;
    private final Clock clock;

    public DashboardService(RecordStore storage, ShelfService shelves) {
        this(storage, shelves, null, null, Clock.systemDefaultZone());
    }

    public DashboardService(RecordStore storage, ShelfService shelves, PolicyService policies,
                            ArchiveService archive, Clock clock) {
        this.storage = storage;
        this.shelves = shelves;
        this.policies = policies;
        this.archive = archive;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public DashboardStats stats() throws java.io.IOException {
        synchronized (storage) {
            return statsLocked();
        }
    }

    private DashboardStats statsLocked() throws java.io.IOException {
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        PolicyService.Policies policy = policies == null
                ? PolicyService.defaultValues() : policies.loadOrDefaults();
        LocalDate today = LocalDate.now(clock);
        Instant now = clock.instant();
        int borrowed = (int) folders.stream().filter(f -> f.status() == FolderStatus.BORROWED).count();
        int overdue = (int) folders.stream().filter(folder -> isOverdue(folder, today)).count();
        int awaiting = (int) folders.stream()
                .filter(f -> f.status() == FolderStatus.BORROWED)
                .filter(f -> awaitingConfirmation(f, policy, today, now))
                .count();
        int missing = (int) folders.stream().filter(f -> f.status() == FolderStatus.MISSING).count();
        int reserved = (int) folders.stream().filter(f -> f.hasActiveReservation(now)).count();
        int candidates = archive != null
                ? archive.candidates().size()
                : (int) folders.stream().filter(f -> isInactiveCandidate(f, policy, today, now)).count();
        int archived = (int) folders.stream().filter(FolderRecord::archived).count();
        int availableShelves = (int) shelves.views().stream()
                .filter(view -> view.status() == ShelfService.CapacityStatus.AVAILABLE)
                .count();
        return new DashboardStats(
                storage.readList(Storage.PATIENTS, com.locaris.models.Patient.class).size(),
                folders.size(), availableShelves, borrowed, overdue, awaiting, missing, reserved,
                candidates, archived);
    }

    public boolean isOverdue(FolderRecord folder) {
        return isOverdue(folder, LocalDate.now(clock));
    }

    private boolean isOverdue(FolderRecord folder, LocalDate today) {
        return folder.status() == FolderStatus.BORROWED && folder.dueDate() != null
                && folder.dueDate().isBefore(today);
    }

    private static boolean awaitingConfirmation(FolderRecord folder, PolicyService.Policies policy,
                                                LocalDate today, Instant now) {
        if (folder.dueDate() == null) return false;
        long overdue = Math.max(0, ChronoUnit.DAYS.between(folder.dueDate(), today));
        if (overdue < policy.awaitingConfirmationDays()) return false;
        boolean claimValid = folder.hasActiveClaim(now);
        if (overdue >= policy.missingAfterDays() && !claimValid) return false;
        return true;
    }

    private static boolean isInactiveCandidate(FolderRecord folder, PolicyService.Policies policy,
                                               LocalDate today, Instant now) {
        if (folder.archived() || folder.status() != FolderStatus.ON_SHELF) return false;
        if (folder.hasActiveReservation(now) || folder.lastActivity() == null) return false;
        return !folder.lastActivity().isAfter(today.minusMonths(policy.archiveInactiveMonths()));
    }
}
