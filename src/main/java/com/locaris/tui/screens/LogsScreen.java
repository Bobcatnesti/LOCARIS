package com.locaris.tui.screens;

import com.locaris.identity.Roles;
import com.locaris.models.LogEntry;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Logs screen (extracted from LocarisTui, Problem 1 A3): scoped log listing. */
public final class LogsScreen {
    private LogsScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<LogEntry> rows = ctx.backend().circulation().logEntriesFor(ctx.user());
        String scope = ctx.user() != null && Roles.requiresVerification(ctx.user().role())
                ? TuiStyles.HELP.render("Your activity only") + "\n\n" : "";
        return scope + (rows.isEmpty() ? TuiStyles.HELP.render("No logs recorded yet.") : ctx.tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ scroll  l logout  Esc menu");
    }

    public static void handleKey(ScreenContext ctx, String key) {
        if ("l".equals(key)) {
            ctx.logout();
        }
    }
}
