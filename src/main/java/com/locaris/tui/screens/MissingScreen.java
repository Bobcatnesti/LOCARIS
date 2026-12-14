package com.locaris.tui.screens;

import com.locaris.models.Employee;
import com.locaris.models.FolderStatus;
import com.locaris.services.MissingService;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/**
 * Missing dashboard screen (extracted from LocarisTui, Problem 1 A5).
 * Rows are scoped in service (D10): handlers see all, others only
 * folders they hold or run.
 */
public final class MissingScreen {
    private MissingScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<MissingService.MissingView> rows = rows(ctx);
        int tab = ctx.missingTab();
        String tabs = (tab == 0 ? TuiStyles.SELECTED.render(" Awaiting confirmation ")
                : TuiStyles.NORMAL.render(" Awaiting confirmation "))
                + "  "
                + (tab == 1 ? TuiStyles.SELECTED.render(" Missing ")
                : TuiStyles.NORMAL.render(" Missing "));
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render(tab == 0
                        ? "No folders are awaiting confirmation."
                        : "No folders are marked missing.")
                : ctx.tableView();
        return tabs + "\n\n" + tableText + "\n\n" + TuiStyles.keyHints(
                "←→ or 1/2 tab  b remind borrower  r remind runner  c record claim  m mark missing  f mark found  Esc back");
    }

    public static List<MissingService.MissingView> rows(ScreenContext ctx) throws IOException {
        return ctx.backend().missing().viewsFor(ctx.user()).stream()
                .filter(view -> ctx.missingTab() == 0
                        ? view.folder().status() == FolderStatus.BORROWED
                                && (view.stage() == MissingService.Stage.AWAITING_CONFIRMATION
                                || view.stage() == MissingService.Stage.CLAIMED)
                        : view.folder().status() == FolderStatus.MISSING)
                .toList();
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        // Tab switching must work even when the current tab is empty.
        if ("1".equals(key)) {
            ctx.setMissingTab(0);
            ctx.setTableCursor(0);
            return;
        }
        if ("2".equals(key)) {
            ctx.setMissingTab(1);
            ctx.setTableCursor(0);
            return;
        }
        MissingService.MissingView selected = selected(ctx);
        if (selected == null) {
            ctx.showError("Select an overdue or missing folder first.");
            return;
        }
        switch (key) {
            case "b" -> remind(ctx, selected, false);
            case "r" -> remind(ctx, selected, true);
            case "c" -> claim(ctx, selected);
            case "f" -> {
                ctx.backend().missing().markFound(ctx.user(), selected.folder().folderNumber());
                ctx.showSuccess("Folder " + selected.folder().folderNumber() + " marked found and returned.");
                ctx.setTableCursor(0);
            }
            case "m" -> {
                ctx.backend().missing().markMissing(ctx.user(), selected.folder().folderNumber());
                ctx.showSuccess("Folder " + selected.folder().folderNumber() + " marked missing.");
                ctx.setTableCursor(0);
            }
            default -> {
            }
        }
    }

    private static MissingService.MissingView selected(ScreenContext ctx) throws IOException {
        List<MissingService.MissingView> rows = rows(ctx);
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }

    private static void remind(ScreenContext ctx, MissingService.MissingView selected, boolean runner)
            throws IOException {
        Employee recipient = ctx.backend().missing().recipientFor(selected.folder(), runner).orElse(null);
        if (recipient == null) {
            ctx.showError("No linked employee account for the " + (runner ? "runner" : "borrower")
                    + ". Choose a different folder or update the employee name.");
            return;
        }
        ctx.backend().missing().remind(ctx.user(), selected.folder().folderNumber(), recipient.id());
        ctx.showSuccess("Reminder sent to " + recipient.displayName() + ".");
    }

    private static void claim(ScreenContext ctx, MissingService.MissingView selected) throws IOException {
        Employee claimant = ctx.backend().missing().recipientFor(selected.folder(), false).orElse(null);
        if (claimant == null) {
            ctx.showError("No linked borrower account. Record the claim from the employee's own account.");
            return;
        }
        ctx.backend().missing().claim(ctx.user(), selected.folder().folderNumber(), claimant.id());
        ctx.showSuccess("Claim recorded for " + claimant.displayName() + ".");
    }
}
