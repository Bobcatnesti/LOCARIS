package com.locaris.tui.screens;

import com.locaris.identity.Capability;
import com.locaris.models.FolderRequest;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Request queue screen (extracted from LocarisTui, Problem 1 A5). Form starters stay in the shell until A5b. */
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

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        switch (key) {
            case "n" -> ctx.startRequestForm();
            case "f" -> ctx.fulfillSelectedRequest();
            case "c" -> ctx.cancelSelectedRequest();
            case "x" -> ctx.startReleaseForm();
            default -> {
            }
        }
    }
}
