package com.locaris.tui.forms;

import com.locaris.identity.Roles;
import com.locaris.models.FolderRecord;
import com.locaris.models.Patient;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Patient + folder form (extracted from LocarisTui, Problem 1 A6c). */
public final class PatientForm {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private PatientForm() {
    }

    public static void start(ScreenContext ctx, Patient patient) throws IOException {
        if (!Roles.canManageFolders(ctx.user())) {
            if (ctx.forms().kind() != LocarisTui.FormKind.NONE) {
                ctx.clearForm();
            }
            ctx.showError("Administrator, Records Officer, or Clerk access is required "
                    + "to manage patients, folders, and shelves.");
            return;
        }
        List<String> labels = List.of("Patient no.", "Date of birth", "Full name", "Phone", "Notes",
                "Folder no.", "Shelf code", "Slot (optional)");
        List<String> placeholders = List.of("e.g. P-00001", "YYYY-MM-DD", "patient full name", "optional",
                "optional", "e.g. F-00001", "e.g. A-01", "e.g. row 2, bay 3");
        List<String> values = new ArrayList<>(List.of("", "", "", "", "", "", "", ""));
        if (patient != null) {
            values.set(0, patient.patientNumber());
            values.set(1, patient.dateOfBirth() == null ? "" : patient.dateOfBirth().format(DATE));
            values.set(2, patient.fullName());
            values.set(3, patient.phone());
            values.set(4, patient.notes());
            Optional<FolderRecord> folder = ctx.backend().archive().list().stream()
                    .filter(f -> f.patientId().equals(patient.id())).findFirst();
            folder.ifPresent(f -> {
                values.set(5, f.folderNumber());
                values.set(6, f.shelfCode());
                values.set(7, f.slotLabel());
            });
        }
        // Publish form state only after the folder lookup above succeeded,
        // so a failed read cannot strand a half-open form with no fields.
        ctx.forms().setKind(LocarisTui.FormKind.PATIENT);
        ctx.forms().setEditingId(patient == null ? "" : patient.id());
        ctx.createFields(labels, placeholders, values);
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        Patient patient;
        LocalDate dob = Validation.date(values[1], "Date of birth", false);
        String username = ctx.user().username();
        if (ctx.forms().editingId().isBlank()) {
            patient = ctx.backend().patients().create(values[0], values[2], dob, values[3], values[4], username);
            try {
                ctx.backend().archive().create(patient.id(), values[5], values[6], values[7], username);
            } catch (IOException | RuntimeException failure) {
                try {
                    ctx.backend().patients().delete(patient.id(), username);
                } catch (IOException | RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
            ctx.showSuccess("Patient and folder " + values[5].toUpperCase(Locale.ROOT) + " added.");
        } else {
            Patient existing = ctx.backend().patients().findById(ctx.forms().editingId())
                    .orElseThrow(() -> new IllegalArgumentException("Patient no longer exists."));
            Validation.required(values[0], "Patient number");
            Validation.required(values[2], "Full name");
            ctx.backend().patients().findByNumber(values[0])
                    .filter(other -> !other.id().equals(existing.id()))
                    .ifPresent(other -> {
                        throw new IllegalArgumentException(
                                "Patient number " + values[0].toUpperCase(Locale.ROOT) + " already exists.");
                    });
            // Mirror PatientService.requireValidDob: Validation.date only
            // checks format, so reject a future DOB before the folder
            // change below can apply (and be audited) on its own.
            if (dob != null && dob.isAfter(LocalDate.now(Clock.systemDefaultZone()))) {
                throw new IllegalArgumentException("Date of birth cannot be in the future.");
            }
            // Apply the folder change first: if it fails (duplicate folder
            // number, unknown shelf), the patient record stays untouched.
            Optional<FolderRecord> folder = ctx.backend().archive().list().stream()
                    .filter(f -> f.patientId().equals(existing.id())).findFirst();
            if (folder.isPresent()) {
                FolderRecord previous = folder.get();
                ctx.backend().archive().update(new FolderRecord(previous.id(), existing.id(), values[5], values[6],
                        previous.archived(), previous.archiveBox(), previous.status(), previous.borrower(),
                        previous.department(), previous.runner(), previous.dueDate(),
                        LocalDate.now(Clock.systemDefaultZone()), previous.createdAt(), previous.missingSince(),
                        previous.claimByEmployeeId(), previous.claimRecordedBy(), previous.claimAt(),
                        previous.claimExpiresAt(), previous.reservedForRequestId(), previous.reservedUntil(),
                        values[7]), username);
            } else if (!values[5].isBlank() || !values[6].isBlank()) {
                Validation.required(values[5], "Folder number");
                Validation.required(values[6], "Shelf code");
                ctx.backend().archive().create(existing.id(), values[5], values[6], values[7], username);
            }
            patient = ctx.backend().patients().update(
                    new Patient(existing.id(), values[0], values[2], dob, values[3], values[4], existing.createdAt()),
                    username);
            ctx.showSuccess("Patient record updated.");
        }
        ctx.clearForm();
    }
}
