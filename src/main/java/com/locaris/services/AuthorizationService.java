package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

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

    /**
     * Resolves free-text identity (borrower/runner/requester fields may
     * store an employee ID, username, or display name depending on the
     * writing path) to one account with fixed priority: exact ID, then
     * exact username, then display name only when it is unambiguous.
     * Ambiguous display-name matches resolve to empty (fail closed)
     * rather than picking an arbitrary first match.
     */
    public static Optional<Employee> resolveEmployee(List<Employee> employees, String text) {
        if (employees == null || text == null || text.isBlank()) {
            return Optional.empty();
        }
        String value = text.trim();
        var byId = employees.stream()
                .filter(employee -> employee.id().equalsIgnoreCase(value))
                .findFirst();
        if (byId.isPresent()) {
            return byId;
        }
        var byUsername = employees.stream()
                .filter(employee -> employee.username().equalsIgnoreCase(value))
                .findFirst();
        if (byUsername.isPresent()) {
            return byUsername;
        }
        List<Employee> byDisplayName = employees.stream()
                .filter(employee -> employee.displayName().equalsIgnoreCase(value))
                .toList();
        return byDisplayName.size() == 1 ? Optional.of(byDisplayName.get(0)) : Optional.empty();
    }

    private static void deny(Employee employee, String action) {
        throw new SecurityException("Role " + Roles.normalize(employee.role())
                + " is not allowed to " + action + ".");
    }
}
