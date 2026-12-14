package com.locaris.tui.forms;

import com.locaris.models.FolderRequest;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.screens.RequestsScreen;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Folder-request form (extracted from LocarisTui, Problem 1 A6d). */
public final class RequestForm {
    private RequestForm() {
    }

    public static void start(ScreenContext ctx) throws IOException {
        FolderRequest selected = RequestsScreen.selected(ctx);
        ctx.forms().setKind(LocarisTui.FormKind.REQUEST);
        ctx.forms().setEditingId("");
        ctx.createFields(
                List.of("Folder no.", "Requester username", "Priority", "Ward / department", "Runner (optional)",
                        "Reserve when returned"),
                List.of("F-00001", "blank = you", "Emergency / Urgent / Routine", "blank = requester ward", "optional",
                        "y or n"),
                List.of(selected == null ? "" : selected.folderNumber(), "", "Routine", "", "", "n"));
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        boolean reserve = reserveWhenReturned(values[5]);
        FolderRequest request = ctx.backend().requests().create(ctx.user(), values[0], values[1], values[2], reserve,
                values[3], values[4]);
        ctx.showSuccess("Request for " + request.folderNumber() + " is "
                + request.status().name().toLowerCase(Locale.ROOT) + ".");
        ctx.clearForm();
        ctx.focusOverlayTable();
    }

    /** Strict y/n parse for "Reserve when returned": anything ambiguous is rejected before the request is created. */
    private static boolean reserveWhenReturned(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.equals("n") || normalized.equals("no") || normalized.equals("false")
                || normalized.equals("0")) {
            return false;
        }
        if (normalized.equals("y") || normalized.equals("yes") || normalized.equals("true")
                || normalized.equals("1")) {
            return true;
        }
        throw new IllegalArgumentException("Reserve when returned must be yes or no.");
    }
}
