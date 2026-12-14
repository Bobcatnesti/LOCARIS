package com.locaris.tui.screens;

import com.locaris.models.Notification;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Inbox screen (extracted from LocarisTui, Problem 1 A3): own notifications. */
public final class InboxScreen {
    private InboxScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        int unread = ctx.backend().notifications().unreadCount(ctx.user());
        List<Notification> rows = ctx.backend().notifications().inbox(ctx.user());
        String heading = TuiStyles.HEADING.render("Unread: " + unread);
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render("Your inbox is empty.")
                : ctx.tableView();
        return heading + "\n\n" + tableText + "\n\n"
                + TuiStyles.keyHints("↑↓ select  r / Enter mark read  a mark all read  Esc back");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        var notifications = ctx.backend().notifications();
        if ("a".equals(key)) {
            int changed = notifications.markAllRead(ctx.user());
            ctx.showSuccess(changed + " notification" + (changed == 1 ? "" : "s") + " marked read.");
            return;
        }
        if ("enter".equals(key) || "r".equals(key)) {
            List<Notification> rows = notifications.inbox(ctx.user());
            Notification selected = rows.isEmpty() ? null
                    : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
            if (selected == null) {
                ctx.showError("There are no notifications to read.");
                return;
            }
            notifications.markRead(ctx.user(), selected.id());
            ctx.showSuccess("Notification marked read.");
        }
    }
}
