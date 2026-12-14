package com.locaris.tui.screens;

import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import com.locaris.models.FolderRecord;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Find folder screen (extracted from LocarisTui, Problem 1 A5). Search cache/forms stay in the shell. */
public final class FindScreen {
    private FindScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        StringBuilder body = new StringBuilder();
        body.append(TuiStyles.tintPlaceholder(ctx.queryView())).append("\n");
        List<FolderRecord> rows = ctx.findFolders();
        body.append(rows.isEmpty() ? TuiStyles.HELP.render("No folders to display.") : ctx.tableView()).append("\n\n");
        FolderRecord selected = selected(ctx);
        if (selected != null) {
            body.append(TuiStyles.LABEL.render("Selected")).append("  ").append(ctx.folderDetails(selected));
        }
        if (ctx.user() != null && Roles.requiresVerification(ctx.user().role()) && !ctx.user().verified()) {
            body.append("\n").append(TuiStyles.WARN_STYLE.render(
                    "Account pending verification — ask an administrator to verify your "
                            + "hospital ID before checking out folders. You can still queue a request."));
        }
        // Only actions this role holds (§5.2); services re-check regardless.
        List<String> hints = new ArrayList<>(List.of("type/scan search", "↑↓ select", "Enter"));
        if (Capability.CHECKOUT.allows(ctx.user())) {
            hints.add("c check out");
        }
        hints.add("r return");
        hints.add("t transfer");
        if (Capability.ARCHIVE.allows(ctx.user())) {
            hints.add("a archive");
        }
        if (Capability.HANDLE_MISSING.allows(ctx.user())) {
            hints.add("m missing");
        }
        hints.add("b label");
        if (Capability.MANAGE_FOLDERS.allows(ctx.user())) {
            hints.add("d delete");
        }
        hints.add("q queue");
        hints.add("Esc menu");
        body.append("\n\n").append(TuiStyles.keyHints(String.join("  ", hints)));
        return body.toString();
    }

    public static FolderRecord selected(ScreenContext ctx) throws IOException {
        List<FolderRecord> rows = ctx.findFolders();
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if ("enter".equals(key)) {
            ctx.enterFindQuery();
        } else if ("c".equals(key) && Capability.CHECKOUT.allows(ctx.user())) {
            startFromSelected(ctx, LocarisTui.FormKind.CHECKOUT);
        } else if ("r".equals(key)) {
            startFromSelected(ctx, LocarisTui.FormKind.RETURN);
        } else if ("t".equals(key)) {
            startFromSelected(ctx, LocarisTui.FormKind.TRANSFER);
        } else if ("a".equals(key) && Capability.ARCHIVE.allows(ctx.user())) {
            toggleArchiveSelected(ctx);
        } else if ("m".equals(key) && Capability.HANDLE_MISSING.allows(ctx.user())) {
            markMissingSelected(ctx);
        } else if ("b".equals(key)) {
            printLabel(ctx);
        } else if ("d".equals(key) && Capability.MANAGE_FOLDERS.allows(ctx.user())) {
            requestDelete(ctx);
        }
    }

    public static void startFromSelected(ScreenContext ctx, LocarisTui.FormKind kind) throws IOException {
        FolderRecord folder = selected(ctx);
        if (folder == null) {
            ctx.showError("Select a folder first.");
            return;
        }
        ctx.startCirculationForm(kind, folder);
    }

    public static void toggleArchiveSelected(ScreenContext ctx) throws IOException {
        FolderRecord folder = selected(ctx);
        if (folder == null) {
            return;
        }
        if (folder.archived()) {
            ArchiveScreen.restoreFolder(ctx, folder);
        } else {
            ArchiveScreen.archiveFolder(ctx, folder);
        }
    }

    public static void markMissingSelected(ScreenContext ctx) throws IOException {
        FolderRecord folder = selected(ctx);
        if (folder == null) {
            ctx.showError("Select a folder first.");
            return;
        }
        // Same guarded, notifying path as the missing dashboard.
        ctx.backend().missing().markMissing(ctx.user(), folder.folderNumber());
        ctx.setTableCursor(0);
        ctx.showSuccess(folder.folderNumber() + " marked missing.");
    }

    public static void printLabel(ScreenContext ctx) throws IOException {
        FolderRecord folder = selected(ctx);
        if (folder == null) {
            ctx.showError("Select a folder first.");
            return;
        }
        var label = ctx.backend().barcodes().exportLabel(folder);
        ctx.showSuccess("Label for " + folder.folderNumber() + " saved to " + label + ".");
    }

    public static void requestDelete(ScreenContext ctx) throws IOException {
        if (selected(ctx) == null) {
            ctx.showError("Select a folder first.");
            return;
        }
        ctx.askConfirmation(LocarisTui.PendingAction.DELETE_FOLDER,
                "Press y to delete the selected folder or n to cancel.");
    }

    public static void deleteSelected(ScreenContext ctx) throws IOException {
        FolderRecord folder = selected(ctx);
        if (folder == null) {
            return;
        }
        ctx.backend().archive().delete(folder.id(), ctx.user().username());
        ctx.setTableCursor(0);
        ctx.showSuccess("Folder " + folder.folderNumber() + " deleted.");
    }
}
