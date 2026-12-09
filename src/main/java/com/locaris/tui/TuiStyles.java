package com.locaris.tui;

import com.williamcallahan.tui4j.compat.lipgloss.Style;
import com.williamcallahan.tui4j.compat.lipgloss.border.StandardBorder;
import com.williamcallahan.tui4j.compat.lipgloss.color.Color;

import java.util.Arrays;
import java.util.stream.Collectors;

/** Terminal palette derived from latestUIReference.html. */
public final class TuiStyles {
    public static final Color BG = Color.color("#0e1317");
    public static final Color PANEL = Color.color("#121a20");
    public static final Color LINE = Color.color("#008787");
    public static final Color FG = Color.color("#d3dde3");
    public static final Color DIM = Color.color("#87afaf");
    public static final Color ACCENT = Color.color("#5cc8c0");
    public static final Color ACCENT_INK = Color.color("#06201e");
    public static final Color OK = Color.color("#86d99a");
    public static final Color WARN = Color.color("#f0c15a");
    public static final Color CRIT = Color.color("#ff7a7a");
    public static final Color ARC = Color.color("#9db7ff");

    public static final Style TITLE = Style.newStyle().foreground(ACCENT).bold(true);
    public static final Style SUBTITLE = Style.newStyle().foreground(DIM);
    public static final Style LABEL = Style.newStyle().foreground(DIM);
    public static final Style HEADING = Style.newStyle().foreground(ACCENT).bold(true);
    public static final Style KEY = Style.newStyle().foreground(ACCENT);
    public static final Style NORMAL = Style.newStyle().foreground(FG);
    public static final Style OK_STYLE = Style.newStyle().foreground(OK);
    public static final Style WARN_STYLE = Style.newStyle().foreground(WARN);
    public static final Style CRIT_STYLE = Style.newStyle().foreground(CRIT);
    public static final Style ARCHIVE_STYLE = Style.newStyle().foreground(ARC);
    public static final Style SELECTED = Style.newStyle().foreground(ACCENT_INK).background(ACCENT).bold(true);
    public static final Style HELP = Style.newStyle().foreground(DIM);

    private TuiStyles() {
    }

    /** Colors the key name of each double-space separated "key action" hint. */
    public static String keyHints(String hints) {
        return Arrays.stream(hints.split("  ")).map(hint -> {
            int space = hint.indexOf(' ');
            return space < 0 ? KEY.render(hint)
                    : KEY.render(hint.substring(0, space)) + HELP.render(hint.substring(space));
        }).collect(Collectors.joining("  "));
    }

    /** TUI4J has no placeholder style setter, so swap its fixed gray (240) for DIM. */
    public static String tintPlaceholder(String inputView) {
        String gray = openingCode(Style.newStyle().foreground(Color.color("240")));
        return gray.isEmpty() ? inputView : inputView.replace(gray, openingCode(HELP));
    }

    /** The escape sequence a style writes before its text; empty without color support. */
    public static String openingCode(Style style) {
        String sample = style.render("x");
        return sample.substring(0, Math.max(0, sample.indexOf('x')));
    }

    public static Style panel(boolean focused) {
        return Style.newStyle()
                .border(StandardBorder.NormalBorder, true, true, true, true)
                .borderForeground(focused ? ACCENT : LINE)
                .padding(0, 1);
    }
}
