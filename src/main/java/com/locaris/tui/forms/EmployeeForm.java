package com.locaris.tui.forms;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Employee form (extracted from LocarisTui, Problem 1 A6c). */
public final class EmployeeForm {
    private EmployeeForm() {
    }

    public static void start(ScreenContext ctx, Employee employee) {
        if (!Roles.canManageEmployees(ctx.user())) {
            if (ctx.forms().kind() != LocarisTui.FormKind.NONE) {
                ctx.clearForm();
            }
            ctx.showError("Administrator access is required to manage employee accounts.");
            return;
        }
        ctx.forms().setKind(LocarisTui.FormKind.EMPLOYEE);
        ctx.forms().setEditingId(employee == null ? "" : employee.id());
        if (employee == null) {
            ctx.createFields(
                    List.of("Username", "Full name", "Role", "Hospital ID", "Department", "Schedule", "Password",
                            "Recovery code"),
                    List.of("login name", "full name", "Doctor / Nurse / Clerk / Receptionist", "physical ID number",
                            "ward or office", "required for doctors", "8+ characters", "8+ characters"),
                    List.of("", "", "", "", "", "", "", ""));
        } else {
            ctx.createFields(
                    List.of("Full name", "Role", "Hospital ID", "Department", "Schedule", "Active (yes/no)"),
                    List.of("full name", "Doctor / Nurse / Clerk / Receptionist", "physical ID number",
                            "ward or office", "required for doctors", "yes"),
                    List.of(employee.displayName(), employee.role(), employee.hospitalId(), employee.department(),
                            employee.schedule(), employee.active() ? "yes" : "no"));
        }
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        if (ctx.forms().editingId().isBlank()) {
            Employee created = ctx.backend().employees().create(ctx.user(), values[0], values[1], values[2],
                    values[3], values[4], values[5], values[6], values[7]);
            ctx.showSuccess("Employee " + created.username() + " created and verified.");
        } else {
            Employee updated = ctx.backend().employees().update(ctx.user(), ctx.forms().editingId(), values[0],
                    values[1], values[2], values[3], values[4], activeValue(values[5]));
            ctx.showSuccess("Employee " + updated.username() + " updated.");
        }
        ctx.clearForm();
    }

    private static boolean activeValue(String value) {
        // Strict sets only (mirrors reserveWhenReturned): blank or
        // prefix garbage must never silently mean "active" — editing an
        // employee also marks the profile verified in the service.
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "y", "yes", "true", "active", "1" -> true;
            case "n", "no", "false", "inactive", "0" -> false;
            default -> throw new IllegalArgumentException("Active must be yes or no.");
        };
    }
}
