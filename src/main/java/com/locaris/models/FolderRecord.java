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
        Instant createdAt,
        LocalDate missingSince,
        String claimByEmployeeId,
        String claimRecordedBy,
        Instant claimAt,
        Instant claimExpiresAt
) {
    public FolderRecord {
        archiveBox = archiveBox == null ? "" : archiveBox;
        borrower = borrower == null ? "" : borrower;
        department = department == null ? "" : department;
        runner = runner == null ? "" : runner;
        claimByEmployeeId = claimByEmployeeId == null ? "" : claimByEmployeeId;
        claimRecordedBy = claimRecordedBy == null ? "" : claimRecordedBy;
        if (status == null) status = FolderStatus.ON_SHELF;
    }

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
                nextStatus, nextBorrower, nextDepartment, nextRunner, nextDueDate, nextLastActivity, createdAt,
                missingSince, claimByEmployeeId, claimRecordedBy, claimAt, claimExpiresAt);
    }

    /** Changes status and activity while preserving claim and missing metadata. */
    public FolderRecord withStatus(FolderStatus nextStatus, LocalDate nextLastActivity) {
        return withState(archived, archiveBox, nextStatus, borrower, department, runner, dueDate,
                nextLastActivity);
    }

    public FolderRecord withMissingSince(LocalDate nextMissingSince) {
        return new FolderRecord(id, patientId, folderNumber, shelfCode, archived, archiveBox, status,
                borrower, department, runner, dueDate, lastActivity, createdAt, nextMissingSince,
                claimByEmployeeId, claimRecordedBy, claimAt, claimExpiresAt);
    }

    public FolderRecord withClaim(String employeeId, String recordedBy, Instant at, Instant expiresAt) {
        return new FolderRecord(id, patientId, folderNumber, shelfCode, archived, archiveBox, status,
                borrower, department, runner, dueDate, lastActivity, createdAt, missingSince,
                employeeId, recordedBy, at, expiresAt);
    }

    public FolderRecord clearClaim() {
        return withClaim("", "", null, null);
    }

    /** Clears every missing/claim field, used when a folder returns or is found. */
    public FolderRecord clearMissingLifecycle() {
        return new FolderRecord(id, patientId, folderNumber, shelfCode, archived, archiveBox, status,
                borrower, department, runner, dueDate, lastActivity, createdAt, null,
                "", "", null, null);
    }

    public boolean hasActiveClaim(Instant now) {
        return claimExpiresAt != null && claimExpiresAt.isAfter(now);
    }
}
