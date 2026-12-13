package com.locaris.tui;

import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.util.List;

/** Menu bar rendering over the visible screens (extracted from LocarisTui, Phase 3). */
final class MenuBarRenderer {

    private MenuBarRenderer() {
    }

    public static String render(List<ScreenDef> visible, int screen, boolean contentZone,
                                int width, boolean compactLayout) {
        Style menuStyle = TuiStyles.panel(false);
        int innerWidth = Math.max(1, width - menuStyle.getHorizontalFrameSize());
        if (compactLayout) {
            // Single truncated line: heading plus as many whole menu tokens
            // as fit on one line (selected token keeps its styling).
            StringBuilder line = new StringBuilder(TuiStyles.HEADING.render("MENU"));
            int used = "MENU".length();
            boolean selectedFitted = false;
            for (int i = 0; i < visible.size(); i++) {
                String key = i == 9 ? "0" : i > 9 ? "Y" : String.valueOf(i + 1);
                String token = String.format(" %s %s ", key, visible.get(i).label());
                int separator = i == 0 ? 1 : 2;
                if (used + separator + token.length() > innerWidth) {
                    break;
                }
                line.append(" ".repeat(separator));
                line.append(i == screen ? (contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token)
                        : TuiStyles.NORMAL.render(token));
                if (i == screen) {
                    selectedFitted = true;
                }
                used += separator + token.length();
            }
            if (!selectedFitted && screen >= 0 && screen < visible.size()) {
                // The selected screen's token fell past the fitted prefix
                // (screens 5-10 at narrow widths): show just the label and
                // that token instead of omitting the selection entirely.
                String key = screen == 9 ? "0" : screen > 9 ? "Y" : String.valueOf(screen + 1);
                String token = String.format(" %s %s ", key, visible.get(screen).label());
                int separator = 1;
                if ("MENU".length() + separator + token.length() <= innerWidth) {
                    line = new StringBuilder(TuiStyles.HEADING.render("MENU"));
                    line.append(" ".repeat(separator));
                    line.append((contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token));
                }
            }
            return TuiRender.renderFullWidth(menuStyle, line.toString(), width);
        }
        StringBuilder body = new StringBuilder();
        int currentWidth = 0;
        for (int i = 0; i < visible.size(); i++) {
            String key = i == 9 ? "0" : i > 9 ? "Y" : String.valueOf(i + 1);
            String token = String.format(" %s %s ", key, visible.get(i).label());
            int tokenWidth = token.length();
            int separatorWidth = currentWidth == 0 ? 0 : 2;
            if (currentWidth > 0 && currentWidth + separatorWidth + tokenWidth > innerWidth) {
                body.append('\n');
                currentWidth = 0;
                separatorWidth = 0;
            }
            if (separatorWidth > 0) body.append("  ");
            body.append(i == screen ? (contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token) : TuiStyles.NORMAL.render(token));
            currentWidth += separatorWidth + tokenWidth;
        }
        return TuiRender.renderFullWidth(menuStyle, TuiStyles.HEADING.render("MENU") + "\n" + body, width);
    }
}
