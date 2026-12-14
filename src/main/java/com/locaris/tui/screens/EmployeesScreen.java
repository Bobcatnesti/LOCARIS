package com.locaris.tui.screens;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiStyles;

import java.io.IOException;
import java.util.List;

/** Employees screen (extracted from LocarisTui, Problem 1 A4; administrator-only by workspace filter). */
public final class EmployeesScreen {
    private EmployeesScreen() {
    }

    public static String view(ScreenContext ctx) throws IOException {
        ctx.refreshTable();
        List<Employee> rows = ctx.backend().employees().list();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No employees yet. Press n to create the first account.") : ctx.tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit / verify  a activate/deactivate  Esc menu");
    }

    public static void handleKey(ScreenContext ctx, String key) throws IOException {
        if ("n".equals(key)) {
            ctx.startEmployeeForm(null);
        } else if ("enter".equals(key) || "e".equals(key)) {
            ctx.startEmployeeForm(selected(ctx));
        } else if ("a".equals(key)) {
            toggleSelected(ctx);
        }
    }

    public static void toggleSelected(ScreenContext ctx) throws IOException {
        if (!Roles.canManageEmployees(ctx.user())) {
            ctx.showError("Administrator access is required to manage employee accounts.");
            return;
        }
        Employee employee = selected(ctx);
        if (employee == null) {
            ctx.showError("Select an employee first.");
            return;
        }
        Employee updated = ctx.backend().employees().setActive(ctx.user(), employee.id(), !employee.active());
        ctx.showSuccess(updated.username() + (updated.active() ? " activated." : " deactivated."));
    }

    private static Employee selected(ScreenContext ctx) throws IOException {
        List<Employee> rows = ctx.backend().employees().list();
        return rows.isEmpty() ? null : rows.get(Math.min(ctx.tableCursor(), rows.size() - 1));
    }
}
