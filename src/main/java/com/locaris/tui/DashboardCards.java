package com.locaris.tui;

import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import com.locaris.models.DashboardStats;
import com.locaris.models.Employee;
import com.locaris.services.DashboardService;
import com.locaris.services.NotificationService;
import com.williamcallahan.tui4j.compat.lipgloss.Join;
import com.williamcallahan.tui4j.compat.lipgloss.Position;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Per-role dashboard metric cards (extracted from LocarisTui, Phase 3). */
final class DashboardCards {

    private final DashboardService dashboard;
    private final NotificationService notifications;

    DashboardCards(DashboardService dashboard, NotificationService notifications) {
        this.dashboard = dashboard;
        this.notifications = notifications;
    }

    private record StatCard(String label, int value, Style style) {
    }

    public String render(Employee user, int width, int height) throws IOException {
        DashboardStats s = dashboard.statsFor(user);
        int unread = user == null ? 0 : notifications.unreadCount(user);
        List<StatCard> cards;
        if (user != null && Roles.requiresVerification(user.role())) {
            cards = List.of(
                    new StatCard("MY BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("MY OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED FOR ME", s.reserved(), TuiStyles.TITLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        } else if (Capability.ARCHIVE.allows(user)) {
            cards = List.of(
                    new StatCard("TOTAL PATIENTS", s.patients(), TuiStyles.TITLE),
                    new StatCard("AVAILABLE SHELVES", s.availableShelves(), TuiStyles.OK_STYLE),
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("ARCHIVE READY", s.archiveCandidates(), TuiStyles.ARCHIVE_STYLE));
        } else if (Capability.MANAGE_FOLDERS.allows(user)) {
            cards = List.of(
                    new StatCard("TOTAL PATIENTS", s.patients(), TuiStyles.TITLE),
                    new StatCard("AVAILABLE SHELVES", s.availableShelves(), TuiStyles.OK_STYLE),
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        } else {
            cards = List.of(
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        }
        int cardSpace = Math.max(1, width - 6);
        if (height < 34) {
            int count = Math.min(4, cards.size());
            return statRow(cards.subList(0, count), cardSpace, count);
        }
        int cols = cards.size() >= 7 ? 4 : 3;
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < cards.size(); i += cols) {
            rows.add(statRow(cards.subList(i, Math.min(i + cols, cards.size())), cardSpace, cols));
        }
        return Join.joinVertical(Position.Left, rows.toArray(new String[0]));
    }

    private String statRow(List<StatCard> row, int cardSpace, int cols) {
        int cardWidth = Math.max(1, cardSpace / cols);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                parts.add("  ");
            }
            StatCard card = row.get(i);
            parts.add(compactStatCard(card.label(), card.value(), card.style(), cardWidth));
        }
        return Join.joinHorizontal(Position.Top, parts.toArray(new String[0]));
    }

    private String compactStatCard(String label, int value, Style valueStyle, int cardWidth) {
        Style style = TuiStyles.panel(false).borderForeground(TuiStyles.LINE);
        return TuiRender.renderFullWidth(style, TuiStyles.LABEL.render(label + " ")
                + valueStyle.copy().bold(true).render(String.valueOf(value)), cardWidth);
    }
}
