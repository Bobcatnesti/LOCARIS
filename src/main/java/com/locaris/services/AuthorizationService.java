package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.util.List;

/**
 * Service-level authorization. The TUI may hide actions, but every mutation
 * is checked here against the persisted employee record.
 */
public final class AuthorizationService {
    private final RecordStore storage;

    public AuthorizationService(RecordStore storage) {
        this.storage = storage;
    }

    public Employee requireActive(String username) throws IOException {
        String normalized = Validation.required(username, "Signed-in user");
        List<Employee> employees = storage.readList(Storage.EMPLOYEES, Employee.class);
        Employee employee = employees.stream()
                .filter(Employee::active)
                .filter(candidate -> candidate.username().equalsIgnoreCase(normalized))
                .findFirst()
                .orElseThrow(() -> new SecurityException("Unknown or inactive account: " + normalized + "."));
        return employee;
    }

    public Employee requireFolderManager(String username) throws IOException {
        Employee employee = requireActive(username);
        if (!Roles.canManageFolders(employee)) {
            deny(employee, "manage patients, folders, and shelves");
        }
        return employee;
    }

    public Employee requireArchiveManager(String username) throws IOException {
        Employee employee = requireActive(username);
        if (!Roles.canArchive(employee)) {
            deny(employee, "archive or restore folders");
        }
        return employee;
    }

    public Employee requireCheckout(String username) throws IOException {
        Employee employee = requireActive(username);
        if (Roles.requiresVerification(employee.role()) && !employee.verified()) {
            throw new SecurityException(
                    "This clinical account is not verified. Ask an administrator to verify the hospital ID.");
        }
        if (!Roles.canCheckout(employee)) {
            deny(employee, "check out, return, or transfer folders");
        }
        return employee;
    }

    public Employee requireMissingHandler(String username) throws IOException {
        Employee employee = requireActive(username);
        if (!Roles.canHandleMissing(employee)) {
            deny(employee, "mark folders missing or send missing reminders");
        }
        return employee;
    }

    /**
     * True when free-text identity (borrower/runner fields store display
     * names, usernames, or ids depending on the path that wrote them)
     * resolves to this employee. Shared by clinical own-scope checks
     * (CirculationService) and scoped reads (DashboardService,
     * MissingService views).
     */
    public static boolean matchesEmployee(String text, Employee employee) {
        if (text == null || employee == null) {
            return false;
        }
        String value = text.trim();
        return !value.isEmpty()
                && (value.equalsIgnoreCase(employee.id())
                || value.equalsIgnoreCase(employee.username())
                || value.equalsIgnoreCase(employee.displayName()));
    }

    private static void deny(Employee employee, String action) {
        throw new SecurityException("Role " + Roles.normalize(employee.role())
                + " is not allowed to " + action + ".");
    }
}
