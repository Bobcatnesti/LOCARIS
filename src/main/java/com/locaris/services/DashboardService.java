package com.locaris.services;

import com.locaris.models.DashboardStats;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;

import java.time.LocalDate;
import java.util.List;

public final class DashboardService {
    private final RecordStore storage;
    private final ShelfService shelves;

    public DashboardService(RecordStore storage, ShelfService shelves) {
        this.storage = storage;
        this.shelves = shelves;
    }

    public DashboardStats stats() throws java.io.IOException {
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        int borrowed = (int) folders.stream().filter(f -> f.status() == FolderStatus.BORROWED).count();
        int overdue = (int) folders.stream().filter(this::isOverdue).count();
        int missing = (int) folders.stream().filter(f -> f.status() == FolderStatus.MISSING).count();
        int archived = (int) folders.stream().filter(FolderRecord::archived).count();
        int availableShelves = (int) shelves.views().stream()
                .filter(view -> view.status() == ShelfService.CapacityStatus.AVAILABLE)
                .count();
        return new DashboardStats(
                storage.readList(Storage.PATIENTS, com.locaris.models.Patient.class).size(),
                folders.size(), availableShelves, borrowed, overdue, missing, archived);
    }

    public boolean isOverdue(FolderRecord folder) {
        return folder.status() == FolderStatus.BORROWED && folder.dueDate() != null
                && folder.dueDate().isBefore(LocalDate.now());
    }
}
