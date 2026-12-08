package com.locaris.tui;

import com.williamcallahan.tui4j.compat.lipgloss.Style;
import com.williamcallahan.tui4j.compat.lipgloss.border.StandardBorder;
import com.williamcallahan.tui4j.compat.lipgloss.color.Color;

/** Terminal palette derived from latestUIReference.html. */
public final class TuiStyles {
    public static final Color BG = Color.color("#0e1317");
    public static final Color PANEL = Color.color("#121a20");
    public static final Color LINE = Color.color("#2b3a45");
    public static final Color FG = Color.color("#d3dde3");
    public static final Color DIM = Color.color("#788b98");
    public static final Color ACCENT = Color.color("#5cc8c0");
    public static final Color ACCENT_INK = Color.color("#06201e");
    public static final Color OK = Color.color("#86d99a");
    public static final Color WARN = Color.color("#f0c15a");
    public static final Color CRIT = Color.color("#ff7a7a");
    public static final Color ARC = Color.color("#9db7ff");

    public static final Style TITLE = Style.newStyle().foreground(ACCENT).bold(true);
    public static final Style SUBTITLE = Style.newStyle().foreground(DIM);
    public static final Style LABEL = Style.newStyle().foreground(DIM);
    public static final Style NORMAL = Style.newStyle().foreground(FG);
    public static final Style OK_STYLE = Style.newStyle().foreground(OK);
    public static final Style WARN_STYLE = Style.newStyle().foreground(WARN);
    public static final Style CRIT_STYLE = Style.newStyle().foreground(CRIT);
    public static final Style ARCHIVE_STYLE = Style.newStyle().foreground(ARC);
    public static final Style SELECTED = Style.newStyle().foreground(ACCENT_INK).background(ACCENT).bold(true);
    public static final Style HELP = Style.newStyle().foreground(DIM);

    private TuiStyles() {
    }

    public static Style panel(boolean focused) {
        return Style.newStyle()
                .border(StandardBorder.NormalBorder, true, true, true, true)
                .borderForeground(focused ? ACCENT : LINE)
                .padding(0, 1);
    }
}
