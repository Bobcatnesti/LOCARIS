package com.locaris.tui;

import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import com.locaris.modules.Logs;
import com.locaris.tui.screens.ArchiveScreen;
import com.locaris.tui.screens.CandidatesScreen;
import com.locaris.tui.screens.FindScreen;
import com.locaris.tui.screens.InboxScreen;
import com.locaris.tui.screens.LogsScreen;
import com.locaris.tui.screens.MissingScreen;
import com.locaris.tui.screens.PatientsScreen;
import com.locaris.tui.screens.RequestsScreen;
import com.locaris.tui.screens.ShelvesScreen;
import com.locaris.tui.screens.SyncScreen;
import com.locaris.tui.screens.EmployeesScreen;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.locaris.tui.TuiRender.fitRight;
import static com.locaris.tui.TuiRender.renderFullWidth;
import static com.locaris.tui.TuiRender.visibleWidth;

/**
 * Shell frame rendering (extracted from LocarisTui, Problem 1 A8):
 * header/stats/menu/footer composition, the tall-terminal two-pass
 * layout with table growth, and the compact/ultra fallback passes.
 * Screen bodies and tables stay with their screens/TableBuilder;
 * this renderer only composes them.
 */
final class ShellRenderer {
    private final LocarisTui shell;
    private final ScreenContext ctx;
    private final TableBuilder tables;

    ShellRenderer(LocarisTui shell, ScreenContext ctx, TableBuilder tables) {
        this.shell = shell;
        this.ctx = ctx;
        this.tables = tables;
    }

    private String screenBody() throws IOException {
        String body;
        if (shell.forms.kind() != LocarisTui.FormKind.NONE) {
            body = formBody();
        } else if (shell.overlay == LocarisTui.Overlay.MISSING) {
            body = MissingScreen.view(ctx);
        } else if (shell.overlay == LocarisTui.Overlay.INBOX) {
            body = InboxScreen.view(ctx);
        } else if (shell.overlay == LocarisTui.Overlay.REQUESTS) {
            body = RequestsScreen.view(ctx);
        } else if (shell.overlay == LocarisTui.Overlay.CANDIDATES) {
            body = CandidatesScreen.view(ctx);
        } else {
            body = switch (shell.currentScreenId()) {
            case FIND -> FindScreen.view(ctx);
            case CHECKOUT, RETURN, TRANSFER -> formBody();
            case SHELVES -> ShelvesScreen.view(ctx);
            case ARCHIVE -> ArchiveScreen.view(ctx);
            case REQUESTS -> RequestsScreen.view(ctx);
            case LOGS -> LogsScreen.view(ctx);
            case PATIENTS -> PatientsScreen.view(ctx);
            case EMPLOYEES -> EmployeesScreen.view(ctx);
            case SYNC -> SyncScreen.view(ctx);
            };
        }
        if (shell.pendingAction != LocarisTui.PendingAction.NONE) {
            String prompt;
            if (shell.pendingAction == LocarisTui.PendingAction.DISCARD_FORM) {
                prompt = "Discard form changes? Press y to discard and continue, n to stay.";
            } else {
                String subject = switch (shell.pendingAction) {
                    case DELETE_PATIENT -> "patient";
                    case DELETE_SHELF -> "shelf";
                    case DELETE_FOLDER -> "folder";
                    default -> "record";
                };
                prompt = "Delete this " + subject + "? This cannot be undone.  y confirm  n cancel";
            }
            body += "\n\n" + TuiStyles.WARN_STYLE.copy().bold(true).render(prompt);
        }
        return body;
    }

    private String formBody() {
        return shell.forms.render();
    }

    private String panel(String title, String body, boolean focused, int panelWidth) {
        Style style = TuiStyles.panel(focused);
        return renderFullWidth(style, TuiStyles.HEADING.render(title.toUpperCase(Locale.ROOT)) + "\n" + body, panelWidth);
    }

    int tableHeight() {
        // Compact passes (see view()) already saved the chrome lines, so a
        // header plus one data row fits; the ultra stage drops to header only.
        if (shell.ultraLayout) {
            return Math.max(1, 1 + shell.extraTableRows);
        }
        if (shell.compactLayout) {
            return Math.max(1, 2 + shell.extraTableRows);
        }
        // Leave room for the persistent header, metric cards, navigation and footer.
        // extraTableRows is set briefly by view() for a second measuring pass.
        int chrome = shell.height >= 34 ? 32 : 29;
        return Math.max(1, shell.height - chrome + shell.extraTableRows);
    }

    private String header() {
        Style style = TuiStyles.panel(false);
        int innerWidth = Math.max(1, shell.width - style.getHorizontalFrameSize());
        String node = "node " + shell.config.nodeId;
        String subtitle = "LOCATION AND ORGANIZATION OF CLINICAL ARCHIVES AND RECORDS INDEXING SYSTEM";
        // Keep spare columns for Lipgloss padding/border accounting so a long node name
        // cannot wrap the final word onto another line.
        int rightReserve = style.getHorizontalFrameSize();
        String line1 = TuiStyles.TITLE.render("LOCARIS")
                + " ".repeat(Math.max(1, innerWidth - visibleWidth("LOCARIS") - visibleWidth(node) - rightReserve))
                + TuiStyles.LABEL.render("node ") + TuiStyles.NORMAL.render(shell.config.nodeId);
        String line2 = TuiStyles.SUBTITLE.render(fitRight(subtitle, innerWidth));
        String content = line1 + "\n" + line2;
        // Own profile (Phase 4): role · name · department · verification,
        // only where the terminal has spare rows (tall layouts).
        if (shell.height >= 34 && shell.user != null) {
            String profile = Roles.normalize(shell.user.role()) + " · " + shell.user.displayName()
                    + (shell.user.department().isBlank() ? "" : " · " + shell.user.department())
                    + (Roles.requiresVerification(shell.user.role())
                            ? shell.user.verified() ? " · verified" : " · pending verification" : "");
            content += "\n" + TuiStyles.LABEL.render(profile);
        }
        return renderFullWidth(style, content, shell.width);
    }

    private String statsCards() throws IOException {
        return shell.dashboardCards.render(shell.user, shell.width, shell.height);
    }

    private String menuBar() {
        return MenuBarRenderer.render(shell.visibleScreens(), shell.screen, shell.contentZone, shell.width, shell.compactLayout);
    }

    private String footer() {
        boolean showSync = shell.syncProvider != null
                && Capability.VIEW_SYNC_STATUS.allows(shell.user);
        return FooterBar.render(shell.user, shell.notice, shell.noticeStyle, shell.compactLayout, shell.width, showSync);
    }

    public String view() {
        if (shell.user == null) {
            try {
                return shell.authScreen.view(ctx);
            } catch (Exception error) {
                Logs.error("Unable to render sign-in screen", error);
                return "LOCARIS\n\nUnable to render the sign-in screen: " + error.getMessage();
            }
        }
        tables.clearRenderCaches();
        try {
            String title;
            if (shell.overlay == LocarisTui.Overlay.MISSING) {
                title = shell.missingTab == 0 ? "Missing · awaiting confirmation" : "Missing · missing";
            } else if (shell.overlay == LocarisTui.Overlay.INBOX) {
                title = "Notification inbox";
            } else if (shell.overlay == LocarisTui.Overlay.REQUESTS) {
                title = "Request queue";
            } else if (shell.overlay == LocarisTui.Overlay.CANDIDATES) {
                title = "Archive candidates";
            } else {
                title = shell.forms.kind() == LocarisTui.FormKind.NONE
                        ? shell.visibleScreens().get(Math.max(0, Math.min(shell.visibleScreens().size() - 1, shell.screen))).label()
                        : shell.forms.title();
            }
            String body = renderBodyOnce();
            String chrome = header() + "\n\n" + statsCards() + "\n\n" + menuBar() + "\n\n";
            String content = panel(title, body, shell.contentZone, shell.width);
            String top = chrome + content;
            String footer = footer();
            int footerLines = footer.split("\\R", -1).length;
            int rawFiller = shell.height - top.split("\\R", -1).length - footerLines - 1;
            int fillerRows = Math.max(0, rawFiller);
            if (fillerRows > 0 && shell.forms.kind() == LocarisTui.FormKind.NONE && tables.tableBuiltThisPass()
                    && tables.table() != null && tables.table().getRows() != null
                    && tables.table().getRows().size() > tables.table().height()) {
                // Grow the table into the leftover rows first, so the space
                // shows more records instead of sitting blank.
                String grownBody;
                shell.extraTableRows = fillerRows;
                try {
                    grownBody = renderBodyOnce();
                } finally {
                    shell.extraTableRows = 0;
                }
                String grownContent = panel(title, grownBody, shell.contentZone, shell.width);
                int remaining = shell.height - (chrome + grownContent).split("\\R", -1).length
                        - footerLines - 1;
                if (remaining >= 0) {
                    if (remaining > 0) {
                        grownContent = panel(title, grownBody + "\n".repeat(remaining),
                                shell.contentZone, shell.width);
                    }
                    return chrome + grownContent + "\n\n" + footer;
                }
                // Growing overshot the terminal height; fall through to padding.
            }
            if (fillerRows > 0) {
                // No table to grow (or it could not absorb the space):
                // stretch the content panel to the footer instead of leaving
                // blank rows between panels.
                String stretched = panel(title, body + "\n".repeat(fillerRows), shell.contentZone, shell.width);
                return chrome + stretched + "\n\n" + footer;
            }
            if (rawFiller < 0) {
                // The normal layout exceeds the terminal height (narrow
                // terminals wrap the menu/footer onto more lines than the
                // fixed chrome budget assumed, and long forms never used
                // that budget at all): re-render one compact pass instead
                // of clipping the footer/notices off the bottom.
                return renderCompact(title);
            }
            return top + "\n\n" + footer;
        } catch (Exception e) {
            Logs.error("Unable to render TUI", e);
            try {
                return header() + "\n\n" + TuiStyles.CRIT_STYLE.render("Unable to render the current screen: " + e.getMessage())
                        + "\n\n" + footer();
            } catch (Exception ignored) {
                return "LOCARIS\n\nUnable to render the current screen: " + e.getMessage();
            }
        }
    }

    /**
     * Compact re-render used only when the normal layout overflows the
     * terminal height: stats cards are omitted, the menu collapses to one
     * truncated line, the footer to one line, blank spacer lines in the
     * body are trimmed, and tables shrink to header+one row. If that
     * still overflows, an ultra stage also drops the blank separator
     * lines between panels and shrinks tables to the header row. The
     * content panel is then padded so the result fills the height
     * exactly. Normal (fitting) sizes never take this path, so their
     * exact-fill layouts are unchanged.
     */
    private String renderCompact(String title) throws IOException {
        shell.compactLayout = true;
        try {
            String body = renderBodyOnce();
            String chrome = header() + "\n\n" + menuBar() + "\n\n";
            String content = panel(title, body, shell.contentZone, shell.width);
            String foot = footer();
            int pad = shell.height - lineCount(chrome + content + "\n\n" + foot);
            if (pad >= 0) {
                if (pad > 0) {
                    content = panel(title, body + "\n".repeat(pad), shell.contentZone, shell.width);
                }
                return chrome + content + "\n\n" + foot;
            }
            shell.ultraLayout = true;
            String ultraBody = renderBodyOnce();
            String ultraChrome = header() + "\n" + menuBar() + "\n";
            String ultraContent = panel(title, ultraBody, shell.contentZone, shell.width);
            String ultraFoot = footer();
            int ultraPad = shell.height - lineCount(ultraChrome + ultraContent + "\n" + ultraFoot);
            if (ultraPad >= 0) {
                if (ultraPad > 0) {
                    ultraContent = panel(title, ultraBody + "\n".repeat(ultraPad), shell.contentZone, shell.width);
                }
                return ultraChrome + ultraContent + "\n" + ultraFoot;
            }
            // Absurdly small terminal: drop body lines from the bottom
            // (hints first, then trailing rows/fields) until it fits.
            List<String> bodyLines = new ArrayList<>(List.of(ultraBody.split("\n", -1)));
            while (!bodyLines.isEmpty()) {
                String candidateBody = String.join("\n", bodyLines);
                String candidateContent = panel(title, candidateBody, shell.contentZone, shell.width);
                String candidate = ultraChrome + candidateContent + "\n" + ultraFoot;
                int candidatePad = shell.height - lineCount(candidate);
                if (candidatePad >= 0) {
                    if (candidatePad > 0) {
                        candidateContent = panel(title, candidateBody + "\n".repeat(candidatePad),
                                shell.contentZone, shell.width);
                        candidate = ultraChrome + candidateContent + "\n" + ultraFoot;
                    }
                    return candidate;
                }
                bodyLines.remove(bodyLines.size() - 1);
            }
            String joined = ultraChrome + ultraContent + "\n" + ultraFoot;
            String[] joinedLines = joined.split("\\R", -1);
            return String.join("\n", List.of(joinedLines).subList(0, Math.min(shell.height, joinedLines.length)));
        } finally {
            shell.compactLayout = false;
            shell.ultraLayout = false;
        }
    }

    private static int lineCount(String text) {
        return text.split("\\R", -1).length;
    }

    private String renderBodyOnce() throws IOException {
        tables.beginPass();
        String body = screenBody();
        if (shell.compactLayout) {
            // Trim blank spacer lines between body sections.
            body = body.replaceAll("\\n\\n+", "\n");
        }
        return body;
    }
}
