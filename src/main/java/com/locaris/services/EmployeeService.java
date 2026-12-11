package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.PasswordService;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Admin-owned employee management.
 *
 * <p>Creation is the verification step: the administrator checks the physical
 * hospital ID, records it once, and stores the employee's schedule. Clinical
 * roles must be verified before they may borrow folders.</p>
 */
public class EmployeeService {
    private final RecordStore storage;
    private final PasswordService passwords;
    private final Clock clock;

    public EmployeeService(RecordStore storage) {
        this(storage, new PasswordService(), Clock.systemDefaultZone());
    }

    public EmployeeService(RecordStore storage, PasswordService passwords, Clock clock) {
        this.storage = storage;
        this.passwords = passwords == null ? new PasswordService() : passwords;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public List<Employee> list() throws IOException {
        return storage.readList(Storage.EMPLOYEES, Employee.class);
    }

    public Optional<Employee> findById(String employeeId) throws IOException {
        return list().stream().filter(employee -> employee.id().equals(employeeId)).findFirst();
    }

    public Optional<Employee> findByUsername(String username) throws IOException {
        String normalized = username == null ? "" : username.trim();
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        return list().stream()
                .filter(employee -> employee.username().equalsIgnoreCase(normalized))
                .findFirst();
    }

    public Optional<Employee> findByHospitalId(String hospitalId) throws IOException {
        String normalized = normalizedHospitalId(hospitalId);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        return list().stream()
                .filter(employee -> employee.hospitalId().equalsIgnoreCase(normalized))
                .findFirst();
    }

    /**
     * Creates an already-verified employee. Only an administrator may call this.
     */
    public Employee create(Employee actor, String username, String displayName, String role,
                           String hospitalId, String department, String schedule,
                           String password, String recoveryCode) throws IOException {
        synchronized (storage) {
            requireAdmin(actor, "create employee accounts");
            return insert(username, displayName, role, hospitalId, department, schedule, password,
                    recoveryCode, actor.username(), clock.instant(), actor.username());
        }
    }

    /**
     * Lifts a pending self-registered account to verified status after the
     * administrator checks the physical hospital ID.
     */
    public Employee verify(Employee actor, String employeeId, String hospitalId, String department,
                           String schedule) throws IOException {
        synchronized (storage) {
            return verifyLocked(actor, employeeId, hospitalId, department, schedule);
        }
    }

    private Employee verifyLocked(Employee actor, String employeeId, String hospitalId, String department,
                                  String schedule) throws IOException {
        requireAdmin(actor, "verify employees");
        String id = Validation.required(hospitalId, "Hospital ID");
        List<Employee> employees = new ArrayList<>(list());
        for (int i = 0; i < employees.size(); i++) {
            Employee employee = employees.get(i);
            if (!employee.id().equals(employeeId)) {
                continue;
            }
            ensureHospitalIdAvailable(id, employee.id(), employees);
            String normalizedSchedule = requiredSchedule(employee.role(), schedule);
            Employee verified = new Employee(employee.id(), employee.username(), employee.displayName(),
                    Roles.normalize(employee.role()), id.trim(), Validation.optional(department),
                    normalizedSchedule, true, actor.username(), clock.instant(),
                    employee.passwordHash(), employee.recoveryHash(), employee.createdAt(), employee.active());
            employees.set(i, verified);
            storage.writeList(Storage.EMPLOYEES, employees);
            audit("EMPLOYEE_VERIFIED", actor.username(), verified);
            return verified;
        }
        throw new IllegalArgumentException("Employee account was not found.");
    }

    public Employee update(Employee actor, String employeeId, String displayName, String role,
                           String hospitalId, String department, String schedule, boolean active)
            throws IOException {
        synchronized (storage) {
            return updateLocked(actor, employeeId, displayName, role, hospitalId, department, schedule, active);
        }
    }

    private Employee updateLocked(Employee actor, String employeeId, String displayName, String role,
                           String hospitalId, String department, String schedule, boolean active)
            throws IOException {
        requireAdmin(actor, "edit employee accounts");
        List<Employee> employees = new ArrayList<>(list());
        for (int i = 0; i < employees.size(); i++) {
            Employee employee = employees.get(i);
            if (!employee.id().equals(employeeId)) {
                continue;
            }
            String normalizedRole = validRole(role);
            String id = Validation.required(hospitalId, "Hospital ID").trim();
            ensureHospitalIdAvailable(id, employee.id(), employees);
            if (employee.id().equals(actor.id()) && !active) {
                throw new IllegalArgumentException("You cannot deactivate your own account.");
            }
            Employee updated = employee.withProfile(
                    Validation.required(displayName, "Full name").trim(),
                    normalizedRole, id, Validation.optional(department),
                    requiredSchedule(normalizedRole, schedule), active)
                    // Saving the admin-maintained profile is the verification step.
                    .withVerified(actor.username(), clock.instant());
            long adminsAfter = employees.stream()
                    .map(candidate -> candidate.id().equals(updated.id()) ? updated : candidate)
                    .filter(candidate -> candidate.active() && Roles.isAdmin(candidate))
                    .count();
            if (adminsAfter == 0) {
                throw new IllegalArgumentException("At least one active administrator must remain.");
            }
            employees.set(i, updated);
            storage.writeList(Storage.EMPLOYEES, employees);
            audit("EMPLOYEE_UPDATED", actor.username(), updated);
            return updated;
        }
        throw new IllegalArgumentException("Employee account was not found.");
    }

    public Employee setActive(Employee actor, String employeeId, boolean active) throws IOException {
        synchronized (storage) {
            return setActiveLocked(actor, employeeId, active);
        }
    }

    private Employee setActiveLocked(Employee actor, String employeeId, boolean active) throws IOException {
        requireAdmin(actor, "activate or deactivate employees");
        List<Employee> employees = new ArrayList<>(list());
        for (int i = 0; i < employees.size(); i++) {
            Employee employee = employees.get(i);
            if (!employee.id().equals(employeeId)) {
                continue;
            }
            if (employee.id().equals(actor.id()) && !active) {
                throw new IllegalArgumentException("You cannot deactivate your own account.");
            }
            if (!active && Roles.isAdmin(employee)) {
                ensureAnotherActiveAdmin(employee.id(), employees);
            }
            Employee updated = employee.withProfile(employee.displayName(), employee.role(),
                    employee.hospitalId(), employee.department(), employee.schedule(), active);
            employees.set(i, updated);
            storage.writeList(Storage.EMPLOYEES, employees);
            audit(active ? "EMPLOYEE_ACTIVATED" : "EMPLOYEE_DEACTIVATED", actor.username(), updated);
            return updated;
        }
        throw new IllegalArgumentException("Employee account was not found.");
    }

    /** Enforced before a checkout so unverified clinical staff cannot take custody. */
    public void requireEligibleToBorrow(Employee employee) {
        if (employee == null) {
            throw new IllegalArgumentException("Sign in before checking out a folder.");
        }
        if (!employee.active()) {
            throw new IllegalArgumentException("This employee account is inactive.");
        }
        if (!Roles.isValid(employee.role())) {
            throw new IllegalArgumentException("This employee account has an unrecognized role.");
        }
        if (Roles.requiresVerification(employee.role()) && !employee.verified()) {
            throw new IllegalArgumentException(
                    "This clinical account is not verified. Ask an administrator to verify the hospital ID.");
        }
    }

    /** Creates the first administrator for a brand-new data directory. */
    public Employee ensureBootstrapAdmin(String username, String displayName, String password,
                                         String recoveryCode) throws IOException {
        synchronized (storage) {
            return ensureBootstrapAdminLocked(username, displayName, password, recoveryCode);
        }
    }

    private Employee ensureBootstrapAdminLocked(String username, String displayName, String password,
                                         String recoveryCode) throws IOException {
        for (Employee existing : list()) {
            if (Roles.isAdmin(existing)) {
                return existing;
            }
        }
        if (findByUsername(username).isPresent()) {
            throw new IllegalStateException("An account named '" + username + "' already exists but is not "
                    + "an administrator; rename or remove it in employees.json, or create an administrator manually.");
        }
        return insert(username, displayName, Roles.ADMIN, "ADMIN-0001", "Records", "",
                password, recoveryCode, "bootstrap", clock.instant(), null);
    }

    private Employee insert(String username, String displayName, String role, String hospitalId,
                            String department, String schedule, String password, String recoveryCode,
                            String verifiedBy, Instant verifiedAt, String auditActorName) throws IOException {
        String normalizedUsername = Validation.required(username, "Username").toLowerCase(Locale.ROOT);
        String normalizedRole = validRole(role);
        String id = Validation.required(hospitalId, "Hospital ID").trim();
        List<Employee> employees = new ArrayList<>(list());
        if (employees.stream().anyMatch(employee -> employee.username().equalsIgnoreCase(normalizedUsername))) {
            throw new IllegalArgumentException("Username " + normalizedUsername + " is already registered.");
        }
        ensureHospitalIdAvailable(id, null, employees);
        String recovery = Validation.required(recoveryCode, "Recovery code");
        if (recovery.length() < 8) {
            throw new IllegalArgumentException("Recovery code must be at least 8 characters.");
        }
        Employee employee = new Employee(UuidGenerator.generateV7().toString(), normalizedUsername,
                Validation.required(displayName, "Full name").trim(), normalizedRole, id,
                Validation.optional(department), requiredSchedule(normalizedRole, schedule),
                true, verifiedBy == null ? "" : verifiedBy, verifiedAt, passwords.hash(password),
                passwords.hash(recovery),
                clock.instant(), true);
        employees.add(employee);
        storage.writeList(Storage.EMPLOYEES, employees);
        audit("EMPLOYEE_CREATED", auditActorName, employee);
        return employee;
    }

    private String validRole(String role) {
        String normalized = Roles.normalize(role);
        if (!Roles.isValid(normalized)) {
            throw new IllegalArgumentException("Role must be one of: " + String.join(", ", Roles.ALL) + ".");
        }
        return normalized;
    }

    private String requiredSchedule(String role, String schedule) {
        String normalized = Validation.optional(schedule);
        if (Roles.requiresSchedule(role) && normalized.isEmpty()) {
            throw new IllegalArgumentException("A schedule is required for Doctor accounts.");
        }
        return normalized;
    }

    private void ensureHospitalIdAvailable(String hospitalId, String exceptEmployeeId,
                                           List<Employee> employees) {
        String normalized = normalizedHospitalId(hospitalId);
        boolean duplicate = employees.stream()
                .filter(employee -> exceptEmployeeId == null || !employee.id().equals(exceptEmployeeId))
                .anyMatch(employee -> employee.hospitalId().equalsIgnoreCase(normalized));
        if (duplicate) {
            throw new IllegalArgumentException("Hospital ID " + normalized + " is already assigned.");
        }
    }

    private void ensureAnotherActiveAdmin(String employeeId, List<Employee> employees) {
        boolean another = employees.stream()
                .anyMatch(employee -> !employee.id().equals(employeeId)
                        && employee.active() && Roles.isAdmin(employee));
        if (!another) {
            throw new IllegalArgumentException("At least one active administrator must remain.");
        }
    }

    private void requireAdmin(Employee actor, String action) throws IOException {
        if (actor == null) {
            throw new SecurityException("Only an administrator may " + action + ".");
        }
        // Re-read the actor from storage: a login-time snapshot must not keep
        // admin rights after the account was demoted or deactivated.
        Employee fresh = findByUsername(actor.username())
                .filter(Employee::active)
                .orElseThrow(() -> new SecurityException("Unknown or inactive account: " + actor.username()));
        if (!Roles.canManageEmployees(fresh)) {
            throw new SecurityException("Only an administrator may " + action + ".");
        }
    }

    private void audit(String action, String actorName, Employee subject) throws IOException {
        java.util.Map<String, String> event = new java.util.LinkedHashMap<>();
        event.put("action", action);
        event.put("actor", actorName == null ? "bootstrap" : actorName);
        event.put("employee", subject.username());
        event.put("hospitalId", subject.hospitalId());
        event.put("role", subject.role());
        event.put("at", clock.instant().toString());
        storage.appendEvent(event);
    }

    private static String normalizedHospitalId(String hospitalId) {
        return hospitalId == null ? "" : hospitalId.trim().toUpperCase(Locale.ROOT);
    }
}
