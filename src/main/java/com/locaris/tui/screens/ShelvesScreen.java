package com.locaris.tui.screens;

import com.locaris.models.Shelf;
import com.locaris.services.ShelfService;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Shelf capacity screen (extracted from LocarisTui, Problem 1 A4). Forms stay in the shell until A5. */
public final class ShelvesScreen {
    private ShelvesScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<ShelfService.ShelfView> rows = ctx.backend().shelves().views();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No shelves configured. Press n to add one.") : ctx.tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit thresholds  d delete  Esc menu");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if ("a".equals(key) || "n".equals(key)) {
            ctx.startShelfForm(null);
        } else if ("e".equals(key) || "enter".equals(key)) {
            ctx.startShelfForm(selected(ctx));
        } else if ("d".equals(key)) {
            requestDelete(ctx);
        }
    }

    public static void requestDelete(ScreenContext ctx) throws IOException {
        if (selected(ctx) == null) {
            ctx.showError("Select a shelf first.");
            return;
        }
        ctx.askConfirmation(com.locaris.tui.LocarisTui.PendingAction.DELETE_SHELF,
                "Press y to delete the selected shelf or n to cancel.");
    }

    public static void deleteSelected(ScreenContext ctx) throws IOException {
        Shelf shelf = selected(ctx);
        if (shelf == null) {
            return;
        }
        ctx.backend().shelves().delete(shelf.id(), ctx.user().username());
        ctx.setTableCursor(0);
        ctx.showSuccess("Shelf " + shelf.code() + " deleted.");
    }

    private static Shelf selected(ScreenContext ctx) throws IOException {
        List<ShelfService.ShelfView> rows = ctx.backend().shelves().views();
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1)).shelf();
    }
}
