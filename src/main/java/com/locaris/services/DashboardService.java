package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.models.DashboardStats;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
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

    /**
     * Stamp-keyed stats memo (G6d): render paths call stats per frame (twice
     * on grow passes). The memo key is the current record stamps, so any
     * intervening write recomputes — freshness semantics unchanged.
     */
    private DashboardStats cachedUnscoped;
    private String cachedStatsKey;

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

    /**
     * Role-scoped counts for the dashboard (D10): Doctor/Nurse see only
     * counts for folders borrowed by themselves (and reservation holds
     * placed for them); every other role — and a null actor (internal
     * callers) — gets the full {@link #stats()}.
     */
    public DashboardStats statsFor(Employee actor) throws java.io.IOException {
        synchronized (storage) {
            if (actor == null) {
                // Fail closed: a null actor gets no counts (internal
                // callers use the unscoped stats() explicitly).
                return new DashboardStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            }
            if (!Roles.requiresVerification(actor.role())) {
                return statsLocked();
            }
            List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
            PolicyService.Policies policy = policies == null
                    ? PolicyService.defaultValues() : policies.load();
            LocalDate today = LocalDate.now(clock);
            Instant now = clock.instant();
            java.util.Map<String, String> requesterByRequestId = new java.util.HashMap<>();
            for (FolderRequest request : storage.readList(Storage.REQUESTS, FolderRequest.class)) {
                requesterByRequestId.put(request.id(), request.requesterEmployeeId());
            }
            int borrowed = 0;
            int overdue = 0;
            int awaiting = 0;
            int missing = 0;
            int reserved = 0;
            for (FolderRecord folder : folders) {
                boolean own = AuthorizationService.matchesEmployee(folder.borrower(), actor);
                if (folder.hasActiveReservation(now)
                        && actor.id().equals(requesterByRequestId.get(folder.reservedForRequestId()))) {
                    reserved++;
                }
                if (folder.status() == FolderStatus.BORROWED && own) {
                    borrowed++;
                    if (isOverdue(folder, today)) {
                        overdue++;
                    }
                    if (awaitingConfirmation(folder, policy, today, now)) {
                        awaiting++;
                    }
                } else if (folder.status() == FolderStatus.MISSING && own) {
                    missing++;
                }
            }
            return new DashboardStats(0, folders.size(), 0, borrowed, overdue, awaiting,
                    missing, reserved, 0, 0);
        }
    }

    private DashboardStats statsLocked() throws java.io.IOException {
        String memoKey = statsMemoKey();
        if (memoKey != null && memoKey.equals(cachedStatsKey) && cachedUnscoped != null) {
            return cachedUnscoped;
        }
        DashboardStats computed = computeStatsLocked();
        cachedUnscoped = computed;
        cachedStatsKey = memoKey;
        return computed;
    }

    private String statsMemoKey() {
        try {
            PolicyService.Policies policy = policies == null
                    ? PolicyService.defaultValues() : policies.load();
            String folders = storage.recordStamp(Storage.FOLDERS);
            String patients = storage.recordStamp(Storage.PATIENTS);
            String shelvesStamp = storage.recordStamp(Storage.SHELVES);
            String requests = storage.recordStamp(Storage.REQUESTS);
            // Null stamp = unknown freshness (RecordStore contract): never memoize then.
            if (folders == null || patients == null || shelvesStamp == null || requests == null) {
                return null;
            }
            // Clock parts: overdue/awaiting/reserved/candidate counts are
            // time-derived; without them the memo would serve stale counts
            // across midnight and claim/hold expiries.
            return folders + "|" + patients + "|" + shelvesStamp + "|" + requests + "|"
                    + LocalDate.now(clock) + "|"
                    + clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MINUTES) + "|"
                    + policy;
        } catch (java.io.IOException | RuntimeException unavailable) {
            return null;
        }
    }

    private DashboardStats computeStatsLocked() throws java.io.IOException {
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        PolicyService.Policies policy = policies == null
                ? PolicyService.defaultValues() : policies.load();
        LocalDate today = LocalDate.now(clock);
        Instant now = clock.instant();
        // Single pass over the folders (stats render on every frame; at
        // 16k folders six separate streams were measurable per render).
        int borrowed = 0;
        int overdue = 0;
        int awaiting = 0;
        int missing = 0;
        int reserved = 0;
        int candidates = 0;
        int archived = 0;
        for (FolderRecord folder : folders) {
            if (folder.archived()) {
                archived++;
            }
            if (folder.hasActiveReservation(now)) {
                reserved++;
            }
            if (folder.status() == FolderStatus.BORROWED) {
                borrowed++;
                if (isOverdue(folder, today)) {
                    overdue++;
                }
                if (awaitingConfirmation(folder, policy, today, now)) {
                    awaiting++;
                }
            } else if (folder.status() == FolderStatus.MISSING) {
                missing++;
            }
            if (archive == null && isInactiveCandidate(folder, policy, today, now)) {
                candidates++;
            }
        }
        if (archive != null) {
            candidates = archive.candidates().size();
        }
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
