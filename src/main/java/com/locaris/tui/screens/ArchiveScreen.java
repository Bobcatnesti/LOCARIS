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
            restoreSelected(ctx);
        } else if ("b".equals(key)) {
            printLabel(ctx);
        }
    }

    public static FolderRecord selected(ScreenContext ctx) throws IOException {
        List<FolderRecord> rows = ctx.backend().archive().list().stream().filter(FolderRecord::archived).toList();
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }

    public static void restoreSelected(ScreenContext ctx) throws IOException {
        restoreFolder(ctx, selected(ctx));
    }

    public static void restoreFolder(ScreenContext ctx, FolderRecord folder) throws IOException {
        if (folder == null) {
            ctx.showError("Select an archived folder first.");
            return;
        }
        FolderRecord result = ctx.backend().archive().restore(folder, ctx.user().username());
        ctx.backend().circulation().restoreEvent(folder, result, ctx.user().username());
        ctx.setTableCursor(0);
        ctx.showSuccess(folder.folderNumber() + " restored to shelf " + folder.shelfCode() + ".");
    }

    public static void archiveFolder(ScreenContext ctx, FolderRecord folder) throws IOException {
        if (folder == null) {
            ctx.showError("Select a folder first.");
            return;
        }
        FolderRecord result = ctx.backend().archive().archive(folder, ctx.user().username());
        ctx.backend().circulation().archiveEvent(folder, result, ctx.user().username());
        ctx.showSuccess(result.folderNumber() + " archived. It remains searchable and is marked *.");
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
}
