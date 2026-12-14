package com.locaris.tui.screens;

import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import com.locaris.models.FolderRequest;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;
import com.locaris.tui.forms.ReleaseForm;
import com.locaris.tui.forms.RequestForm;

import java.io.IOException;
import java.util.List;

/** Request queue screen (extracted from LocarisTui, Problem 1 A5/A6d). */
public final class RequestsScreen {
    private RequestsScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<FolderRequest> rows = rows(ctx);
        String heading = TuiStyles.HEADING.render("Active requests: " + rows.size());
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render("No active requests. Press n to request a folder.")
                : ctx.tableView();
        String hints = Capability.RELEASE_HOLD.allows(ctx.user())
                ? "↑↓ select  n new  f fulfill  c cancel  x release hold  Esc back"
                : "↑↓ select  n new  f fulfill  c cancel  Esc back";
        return heading + "\n\n" + tableText + "\n\n" + TuiStyles.keyHints(hints);
    }

    public static List<FolderRequest> rows(ScreenContext ctx) throws IOException {
        return ctx.backend().requests().queueFor(ctx.user());
    }

    public static FolderRequest selected(ScreenContext ctx) throws IOException {
        List<FolderRequest> rows = rows(ctx);
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        switch (key) {
            case "n" -> RequestForm.start(ctx);
            case "f" -> fulfillSelected(ctx);
            case "c" -> cancelSelected(ctx);
            case "x" -> ReleaseForm.start(ctx);
            default -> {
            }
        }
    }

    public static void fulfillSelected(ScreenContext ctx) throws IOException {
        FolderRequest selected = selected(ctx);
        if (selected == null) {
            ctx.showError("Select a request first.");
            return;
        }
        if (!ctx.user().id().equals(selected.requesterEmployeeId()) && !Roles.canWorkQueue(ctx.user())) {
            ctx.showError("Only the requester or a queue worker may fulfill this request.");
            return;
        }
        ctx.backend().requests().fulfill(ctx.user(), selected.id(), "");
        ctx.showSuccess("Request for " + selected.folderNumber() + " fulfilled.");
        ctx.setTableCursor(0);
    }

    public static void cancelSelected(ScreenContext ctx) throws IOException {
        FolderRequest selected = selected(ctx);
        if (selected == null) {
            ctx.showError("Select a request first.");
            return;
        }
        if (!ctx.user().id().equals(selected.requesterEmployeeId()) && !Roles.canWorkQueue(ctx.user())) {
            ctx.showError("Only the requester or a queue worker may cancel this request.");
            return;
        }
        ctx.backend().requests().cancel(ctx.user(), selected.id(), "Cancelled from the request queue");
        ctx.showSuccess("Request for " + selected.folderNumber() + " cancelled.");
        ctx.setTableCursor(0);
    }
}
