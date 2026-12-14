package com.locaris.tui.screens;

import com.locaris.identity.Roles;
import com.locaris.models.FolderRecord;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Archive candidates overlay (extracted from LocarisTui, Problem 1 A4):
 * Admin/Records Officer only (alt+a gated, service re-checks). Owns
 * approval orchestration over the backend archive/circulation services.
 */
public final class CandidatesScreen {
    private CandidatesScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<FolderRecord> rows = ctx.backend().archive().candidates();
        String heading = TuiStyles.HEADING.render("Candidates: " + rows.size()
                + "  ·  selected: " + ctx.candidateSelection().size()
                + "  ·  inactive months: " + ctx.backend().archive().inactiveMonths());
        String tableText = rows.isEmpty()
                ? TuiStyles.OK_STYLE.render("No folders meet the archive inactivity rule right now.")
                : ctx.tableView();
        return heading + "\n\n" + tableText + "\n\n"
                + TuiStyles.keyHints("↑↓ select  space select  a approve selected  p approve all  Esc back");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if (!Roles.canArchive(ctx.user())) {
            ctx.showError("Records Officer or Administrator access is required to review archive candidates.");
            return;
        }
        if ("space".equals(key) || " ".equals(key)) {
            FolderRecord folder = selected(ctx);
            if (folder == null) {
                ctx.showError("There are no archive candidates.");
                return;
            }
            if (!ctx.candidateSelection().remove(folder.id())) {
                ctx.candidateSelection().add(folder.id());
            }
            return;
        }
        if ("a".equals(key) || "enter".equals(key)) {
            approve(ctx, false);
            return;
        }
        if ("p".equals(key)) {
            approve(ctx, true);
        }
    }

    private static void approve(ScreenContext ctx, boolean all) throws IOException {
        List<FolderRecord> rows = ctx.backend().archive().candidates();
        List<String> ids = new ArrayList<>();
        if (all) {
            rows.forEach(folder -> ids.add(folder.id()));
        } else if (!ctx.candidateSelection().isEmpty()) {
            ids.addAll(ctx.candidateSelection());
        } else {
            FolderRecord selected = selectedRow(ctx, rows);
            if (selected != null) ids.add(selected.id());
        }
        if (ids.isEmpty()) {
            ctx.showError("Select at least one archive candidate.");
            return;
        }
        var approved = ctx.backend().archive().approveCandidates(ctx.user(), ids);
        Map<String, FolderRecord> beforeById = new HashMap<>();
        rows.forEach(folder -> beforeById.put(folder.id(), folder));
        for (FolderRecord folder : approved) {
            ctx.backend().circulation().archiveEvent(
                    beforeById.getOrDefault(folder.id(), folder), folder, ctx.user().username());
        }
        ctx.candidateSelection().clear();
        ctx.setTableCursor(0);
        ctx.showSuccess(approved.size() + " folder" + (approved.size() == 1 ? "" : "s")
                + " approved and moved to long-term archive.");
    }

    private static FolderRecord selected(ScreenContext ctx) throws IOException {
        return selectedRow(ctx, ctx.backend().archive().candidates());
    }

    private static FolderRecord selectedRow(ScreenContext ctx, List<FolderRecord> rows) {
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }
}
