package com.locaris.models;

import java.time.Instant;
import java.time.LocalDate;

public record FolderRecord(
        String id,
        String patientId,
        String folderNumber,
        String shelfCode,
        boolean archived,
        String archiveBox,
        FolderStatus status,
        String borrower,
        String department,
        String runner,
        LocalDate dueDate,
        LocalDate lastActivity,
        Instant createdAt
) {
    public FolderRecord withState(
            boolean nextArchived,
            String nextArchiveBox,
            FolderStatus nextStatus,
            String nextBorrower,
            String nextDepartment,
            String nextRunner,
            LocalDate nextDueDate,
            LocalDate nextLastActivity
    ) {
        return new FolderRecord(id, patientId, folderNumber, shelfCode, nextArchived, nextArchiveBox,
                nextStatus, nextBorrower, nextDepartment, nextRunner, nextDueDate, nextLastActivity, createdAt);
    }
}
