package com.locaris.tui;

import com.williamcallahan.tui4j.compat.lipgloss.Style;

/** Shared static rendering helpers extracted from LocarisTui (Phase 3). */
public final class TuiRender {

    /** Precompiled once (G6d): renderFullWidth runs per panel per frame; String.replaceAll recompiles per call otherwise. */
    private static final java.util.regex.Pattern ANSI_PATTERN =
            java.util.regex.Pattern.compile("\\u001B\\[[;?0-9]*[ -/]*[@-~]");

    private TuiRender() {
    }

    public static int visibleWidth(String text) {
        return text == null ? 0 : text.length();
    }

    public static String renderFullWidth(Style style, String content, int targetWidth) {
        int requestedWidth = Math.max(1, targetWidth - style.getHorizontalFrameSize());
        String rendered = style.width(requestedWidth).render(content);
        int renderedWidth = rendered.lines().mapToInt(line ->
                ANSI_PATTERN.matcher(line).replaceAll("").length()).max().orElse(0);
        if (renderedWidth < targetWidth) {
            requestedWidth += targetWidth - renderedWidth;
            rendered = style.width(requestedWidth).render(content);
        }
        return rendered;
    }

    public static String fitRight(String text, int width) {
        String value = text == null ? "" : text;
        if (width <= 0) return "";
        if (value.length() >= width) return value.substring(0, width);
        return value + " ".repeat(width - value.length());
    }

    public static String truncateVisible(String styled, int maxVisible) {
        if (maxVisible <= 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(styled.length());
        int visible = 0;
        int i = 0;
        // True while an SGR opening copied to the output has not yet been
        // closed by a copied reset, so truncation can close it iff needed.
        boolean styledOpen = false;
        boolean truncated = false;
        while (i < styled.length()) {
            char c = styled.charAt(i);
            if (c == '\u001B' && i + 1 < styled.length() && styled.charAt(i + 1) == '[') {
                int j = i + 2;
                while (j < styled.length() && !(styled.charAt(j) >= '@' && styled.charAt(j) <= '~')) {
                    j++;
                }
                int end = Math.min(styled.length(), j + 1);
                char finalByte = j < styled.length() ? styled.charAt(j) : '\0';
                String params = styled.substring(i + 2, Math.min(j, styled.length()));
                boolean reset = finalByte == 'm' && isSgrResetParams(params);
                if (visible >= maxVisible && !reset) {
                    // Budget already spent: never copy a dangling opening
                    // for a segment whose visible text will not be shown.
                    // Skip it and keep scanning so a following reset (the
                    // one closing the last visible segment) is still copied.
                    i = end;
                    continue;
                }
                out.append(styled, i, end);
                if (finalByte == 'm') {
                    styledOpen = !reset;
                }
                i = end;
                continue;
            }
            if (visible >= maxVisible) {
                truncated = true;
                break;
            }
            out.append(c);
            visible++;
            i++;
        }
        if (styledOpen && (truncated || visible >= maxVisible)) {
            out.append("\u001B[0m");
        }
        return out.toString();
    }

    private static boolean isSgrResetParams(String params) {
        if (params.isEmpty()) {
            return true;
        }
        for (String part : params.split(";", -1)) {
            if (!part.isEmpty() && !part.equals("0")) {
                return false;
            }
        }
        return true;
    }
}
