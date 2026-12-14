package com.locaris.tui.screens;

import com.locaris.models.FolderRecord;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Archive screen (extracted from LocarisTui, Problem 1 A4). */
public final class ArchiveScreen {
    private ArchiveScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<FolderRecord> rows = ctx.backend().archive().list().stream()
                .filter(FolderRecord::archived).toList();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No folders in long-term archive.") : ctx.tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  r restore to original shelf  b label  Alt+A candidates  Esc menu")
                + "\n" + TuiStyles.ARCHIVE_STYLE.render("* archived: searchable; restore before checkout");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if ("r".equals(key)) {
            ctx.restoreSelectedArchive();
        } else if ("b".equals(key)) {
            ctx.printSelectedLabel();
        }
    }
}
