package com.locaris.tui.forms;

import com.locaris.identity.Roles;
import com.locaris.models.FolderRequest;
import com.locaris.models.RequestStatus;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.screens.RequestsScreen;

import java.io.IOException;
import java.util.List;

/** Release-hold form (extracted from LocarisTui, Problem 1 A6d). */
public final class ReleaseForm {
    private ReleaseForm() {
    }

    public static void start(ScreenContext ctx) throws IOException {
        FolderRequest selected = RequestsScreen.selected(ctx);
        if (selected == null) {
            ctx.showError("Select a request first.");
            return;
        }
        if (selected.status() != RequestStatus.RESERVED) {
            ctx.showError("Only a reserved hold can be released.");
            return;
        }
        if (!Roles.canReleaseHold(ctx.user())) {
            ctx.showError("Only Records or an administrator may release a reservation hold.");
            return;
        }
        ctx.forms().setKind(LocarisTui.FormKind.RELEASE);
        ctx.forms().setEditingId(selected.id());
        ctx.createFields(List.of("Release reason"), List.of("required"), List.of(""));
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        ctx.backend().requests().release(ctx.user(), ctx.forms().editingId(), values[0]);
        ctx.showSuccess("Reservation hold released.");
        ctx.clearForm();
        ctx.focusOverlayTable();
    }
}
