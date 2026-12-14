package com.locaris.tui.screens;

import com.locaris.identity.Roles;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/**
 * Sync status screen (extracted from LocarisTui, Problem 1 A3): renders
 * the running node's sync snapshot and, for administrators, the
 * sync/ping action plus per-file conflict resolution (ours/theirs/abort).
 */
public final class SyncScreen {
    private SyncScreen() {
    }

    public static String view(ScreenContext ctx) {
        var provider = ctx.syncProvider();
        if (provider == null) {
            return TuiStyles.HELP.render("Sync is not configured in this mode.")
                    + "\n\n" + TuiStyles.keyHints("Esc menu");
        }
        var status = provider.status();
        StringBuilder body = new StringBuilder();
        body.append("Mode          ").append(status.mode()).append("\n");
        body.append("Node          ").append(status.nodeId()).append("\n");
        body.append("Remote        ")
                .append(status.remote().isBlank() ? "(local only)" : status.remote()).append("\n");
        body.append("Last sync     ")
                .append(status.lastSyncAt() == null ? "-" : status.lastSyncAt().toString()).append("\n");
        body.append("Result        ").append(status.lastResult()).append("\n");
        body.append("Conflict      ").append(status.conflict()
                ? TuiStyles.CRIT_STYLE.render("YES — resolve before syncing again")
                : "none").append("\n");
        if (!status.detail().isBlank()) {
            body.append("Detail        ").append(status.detail()).append("\n");
        }
        var files = status.conflictedFiles();
        if (!files.isEmpty()) {
            body.append("\nConflicts (yours is in the working tree; theirs is preserved):\n");
            int cursor = Math.min(ctx.tableCursor(), files.size() - 1);
            for (int i = 0; i < files.size(); i++) {
                body.append(i == cursor ? "> " : "  ").append(files.get(i)).append("\n");
            }
        }
        boolean admin = Roles.isAdmin(ctx.user());
        // B5 polish: for a centralized client the action is a ping, not a sync.
        String syncAction = "centralized".equals(status.mode()) ? "s ping master" : "s sync now";
        String hints = admin
                ? (files.isEmpty() ? syncAction + "  Esc menu"
                        : "↑↓ select  o keep ours  t take theirs  a abort merge  " + syncAction + "  Esc menu")
                : (files.isEmpty() ? "Esc menu" : "↑↓ select  Esc menu");
        body.append("\n").append(TuiStyles.keyHints(hints));
        return body.toString();
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        var provider = ctx.syncProvider();
        if (provider == null) {
            return;
        }
        if ("s".equals(key) && Roles.isAdmin(ctx.user())) {
            provider.syncNow();
            ctx.showSuccess(("centralized".equals(provider.status().mode())
                    ? "Master reachable: " : "Sync completed: ")
                    + provider.status().lastResult());
            return;
        }
        if (!Roles.isAdmin(ctx.user())) {
            return;
        }
        var files = provider.conflictedFiles();
        String selected = files.isEmpty() ? null
                : files.get(Math.min(ctx.tableCursor(), files.size() - 1));
        if ("o".equals(key) && selected != null) {
            provider.resolveConflict(selected, false);
            ctx.showSuccess("Kept ours for " + selected);
        } else if ("t".equals(key) && selected != null) {
            provider.resolveConflict(selected, true);
            ctx.showSuccess("Took theirs for " + selected);
        } else if ("a".equals(key) && !files.isEmpty()) {
            provider.abortMerge();
            ctx.setTableCursor(0);
            ctx.showSuccess("Merge aborted");
        }
    }
}
