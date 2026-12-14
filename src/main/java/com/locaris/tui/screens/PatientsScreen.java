package com.locaris.tui.screens;

import com.locaris.models.Patient;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Patients screen (extracted from LocarisTui, Problem 1 A4). Forms stay in the shell until A5. */
public final class PatientsScreen {
    private PatientsScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<Patient> rows = ctx.backend().patients().list();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No patients yet. Press n to add a patient and folder.") : ctx.tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit  d delete  Esc menu");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if ("n".equals(key)) {
            ctx.startPatientForm(null);
        } else if ("enter".equals(key) || "e".equals(key)) {
            ctx.startPatientForm(selected(ctx));
        } else if ("d".equals(key)) {
            requestDelete(ctx);
        }
    }

    public static void requestDelete(ScreenContext ctx) throws IOException {
        if (selected(ctx) == null) {
            ctx.showError("Select a patient first.");
            return;
        }
        ctx.askConfirmation(com.locaris.tui.LocarisTui.PendingAction.DELETE_PATIENT,
                "Press y to delete the selected patient or n to cancel.");
    }

    public static void deleteSelected(ScreenContext ctx) throws IOException {
        Patient patient = selected(ctx);
        if (patient == null) {
            return;
        }
        ctx.backend().patients().delete(patient.id(), ctx.user().username());
        ctx.setTableCursor(0);
        ctx.showSuccess("Patient " + patient.patientNumber() + " deleted.");
    }

    private static Patient selected(ScreenContext ctx) throws IOException {
        List<Patient> rows = ctx.backend().patients().list();
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }
}
