package com.locaris.tui;

import com.locaris.identity.Capability;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.util.ArrayList;
import java.util.List;

/** Footer shortcut-hint bar for the signed-in role (extracted from LocarisTui, Phase 3). */
final class FooterBar {

    private FooterBar() {
    }

    public static String render(com.locaris.models.Employee user, String notice,
                                Style noticeStyle, boolean compactLayout, int width,
                                boolean showSyncHint) {
        // Colorize each shortcut group explicitly: keyHints() splits groups
        // on double spaces, but this line is single-spaced, which would
        // otherwise leave everything after the first token in one color.
        // Only shortcuts registered for this role are advertised (Phase 2).
        List<String> hintParts = new ArrayList<>(List.of(
                TuiStyles.keyHints("↑↓"),
                TuiStyles.keyHints("←→"),
                TuiStyles.keyHints("1-9/0")));
        if (Capability.MANAGE_FOLDERS.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+N patient"));
            hintParts.add(TuiStyles.keyHints("Alt+S shelf"));
        }
        if (Capability.OPERATIONAL_POLICIES.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+P policy"));
        }
        if (Capability.HANDLE_MISSING.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+M missing"));
        }
        hintParts.add(TuiStyles.keyHints("Alt+I inbox"));
        hintParts.add(TuiStyles.keyHints("q queue"));
        if (Capability.ARCHIVE.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+A archive"));
        }
        if (showSyncHint) {
            hintParts.add(TuiStyles.keyHints("Alt+Y sync"));
        }
        hintParts.add(TuiStyles.keyHints("Alt+Q logout"));
        String help = String.join(" ", hintParts);
        Style style = TuiStyles.panel(false);
        if (compactLayout) {
            // One truncated line: a notice (error/success) wins over the
            // shortcut help so it never gets clipped away.
            int innerWidth = Math.max(1, width - style.getHorizontalFrameSize());
            String single = notice != null && !notice.isBlank()
                    ? noticeStyle.render(notice) : help;
            return TuiRender.renderFullWidth(style, TuiRender.truncateVisible(single, innerWidth), width);
        }
        String text = help;
        if (notice != null && !notice.isBlank()) {
            text += "\n" + noticeStyle.render(notice);
        }
        return TuiRender.renderFullWidth(style, text, width);
    }
}
