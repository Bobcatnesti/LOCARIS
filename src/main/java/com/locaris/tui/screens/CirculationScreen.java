package com.locaris.tui.screens;

import com.locaris.models.FolderRecord;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Circulation forms (extracted from LocarisTui, Problem 1 A6a):
 * check out / return / ward transfer starters and submits. Clinical
 * own-scope is service-enforced; the prefill here is presentation only.
 */
public final class CirculationScreen {
    private CirculationScreen() {
    }

    public static void startForm(ScreenContext ctx, LocarisTui.FormKind kind, FolderRecord folder) {
        ctx.forms().setKind(kind);
        ctx.forms().setEditingId("");
        List<String> labels;
        List<String> placeholders;
        List<String> values = new ArrayList<>();
        if (kind == LocarisTui.FormKind.CHECKOUT) {
            labels = List.of("Folder no.", "Borrower", "Ward / dept", "Runner", "Due date");
            placeholders = List.of("e.g. F-00001", "borrower name", "ward or department", "nurse / orderly", "YYYY-MM-DD");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(""); values.add(""); values.add("");
            values.add(LocalDate.now(Clock.systemDefaultZone())
                    .plusDays(ctx.backend().policies().loadOrDefaults().loanDays()).toString());
        } else if (kind == LocarisTui.FormKind.RETURN) {
            labels = List.of("Folder no.", "Returned by");
            placeholders = List.of("e.g. F-00001", "person returning folder");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(folder == null ? "" : (folder.runner().isBlank() ? folder.borrower() : folder.runner()));
        } else {
            labels = List.of("Folder no.", "From ward", "To ward", "Runner");
            placeholders = List.of("e.g. F-00001", "current ward", "destination ward", "runner name");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(folder == null ? "" : folder.department()); values.add(""); values.add("");
        }
        ctx.createFields(labels, placeholders, values);
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        switch (ctx.forms().kind()) {
            case CHECKOUT -> submitCheckout(ctx, values);
            case RETURN -> submitReturn(ctx, values);
            case TRANSFER -> submitTransfer(ctx, values);
            default -> {
            }
        }
    }

    private static void submitCheckout(ScreenContext ctx, String[] values) throws IOException {
        ctx.backend().employees().requireEligibleToBorrow(ctx.user());
        LocalDate due = Validation.date(values[4], "Due date", true);
        if (due.isBefore(LocalDate.now(Clock.systemDefaultZone()))) {
            throw new IllegalArgumentException("Due date cannot be in the past.");
        }
        FolderRecord folder = ctx.backend().circulation().checkout(
                ctx.backend().barcodes().normalizeScan(values[0]), values[1], values[2], values[3],
                due, ctx.user().username());
        ctx.showSuccess("Checked out " + folder.folderNumber() + " to " + folder.borrower() + ".");
        ctx.exitFolderForm();
    }

    private static void submitReturn(ScreenContext ctx, String[] values) throws IOException {
        FolderRecord folder = ctx.backend().circulation().returnFolder(
                ctx.backend().barcodes().normalizeScan(values[0]), values[1], ctx.user().username());
        ctx.showSuccess("Returned " + folder.folderNumber() + ".");
        ctx.exitFolderForm();
    }

    private static void submitTransfer(ScreenContext ctx, String[] values) throws IOException {
        FolderRecord folder = ctx.backend().circulation().transfer(
                ctx.backend().barcodes().normalizeScan(values[0]), values[1], values[2], values[3],
                ctx.user().username());
        ctx.showSuccess("Transferred " + folder.folderNumber() + " to " + folder.department() + ".");
        ctx.exitFolderForm();
    }
}
