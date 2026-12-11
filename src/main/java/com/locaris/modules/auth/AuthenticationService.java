package com.locaris.modules.auth;

import com.locaris.identity.Roles;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class AuthenticationService {
    /**
     * Valid-format hash verified for unknown/inactive usernames so a failed
     * sign-in costs the same PBKDF2 work either way (no timing oracle for
     * account existence). The key bytes are zeros, never a real credential.
     */
    private static final String DUMMY_HASH =
            "pbkdf2-sha256$120000$AAAAAAAAAAAAAAAAAAAAAA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    private final RecordStore storage;
    private final PasswordService passwords;
    private final Clock clock;

    public AuthenticationService(RecordStore storage) {
        this(storage, new PasswordService(), Clock.systemDefaultZone());
    }

    public AuthenticationService(RecordStore storage, PasswordService passwords) {
        this(storage, passwords, Clock.systemDefaultZone());
    }

    public AuthenticationService(RecordStore storage, PasswordService passwords, Clock clock) {
        this.storage = storage;
        this.passwords = passwords == null ? new PasswordService() : passwords;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public Optional<Employee> authenticate(String username, String password) throws IOException {
        String normalized = Validation.required(username, "Username").toLowerCase(Locale.ROOT);
        Employee candidate = storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .filter(Employee::active)
                .filter(employee -> employee.username().equalsIgnoreCase(normalized))
                .findFirst()
                .orElse(null);
        if (candidate == null) {
            passwords.verify(password, DUMMY_HASH);
            return Optional.empty();
        }
        return passwords.verify(password, candidate.passwordHash())
                ? Optional.of(candidate)
                : Optional.empty();
    }

    /**
     * Self-registration path kept for front-desk clerks and legacy callers.
     * New clinical accounts created here stay unverified until an
     * administrator records their hospital ID. Privileged roles
     * (Administrator, Records Officer) can never be self-registered — an
     * administrator must create them via {@code EmployeeService} — and
     * unknown roles are rejected outright.
     */
    public Employee register(String username, String displayName, String role, String password,
                             String recoveryCode) throws IOException {
        String normalized = Validation.required(username, "Username").toLowerCase(Locale.ROOT);
        Validation.required(displayName, "Display name");
        String normalizedRole = Roles.normalize(role);
        Validation.required(normalizedRole, "Role");
        if (!Roles.isValid(normalizedRole)) {
            throw new IllegalArgumentException("Role must be one of: " + String.join(", ", Roles.ALL) + ".");
        }
        if (Roles.ADMIN.equals(normalizedRole) || Roles.RECORDS_OFFICER.equals(normalizedRole)) {
            throw new SecurityException("Administrator and Records Officer accounts must be created by an administrator.");
        }
        String recovery = Validation.required(recoveryCode, "Recovery code");
        requireRecoveryLength(recovery);
        // Hash outside the storage monitor; the duplicate check and write
        // below stay atomic under it.
        String passwordHash = passwords.hash(password);
        String recoveryHash = passwords.hash(recovery);
        synchronized (storage) {
            List<Employee> employees = new ArrayList<>(storage.readList(Storage.EMPLOYEES, Employee.class));
            if (employees.stream().anyMatch(employee -> employee.username().equalsIgnoreCase(normalized))) {
                throw new IllegalArgumentException("Username " + normalized + " is already registered.");
            }
            Employee employee = new Employee(UuidGenerator.generateV7().toString(), normalized,
                    displayName.trim(), normalizedRole, "", "", "", false, "", null,
                    passwordHash, recoveryHash, Instant.now(clock), true);
            employees.add(employee);
            storage.writeList(Storage.EMPLOYEES, employees);
            auditQuietly("ACCOUNT_REGISTERED", normalized);
            return employee;
        }
    }

    /**
     * Resets the password after proving the recovery code, and rotates the
     * recovery code to {@code newRecoveryCode} so a once-learned code cannot
     * be replayed forever. Unknown, inactive, and wrong-code attempts all
     * fail with the same message.
     */
    public void recover(String username, String recoveryCode, String newPassword,
                        String newRecoveryCode) throws IOException {
        String normalized = Validation.required(username, "Username").toLowerCase(Locale.ROOT);
        synchronized (storage) {
            List<Employee> employees = new ArrayList<>(storage.readList(Storage.EMPLOYEES, Employee.class));
            for (int i = 0; i < employees.size(); i++) {
                Employee employee = employees.get(i);
                if (!employee.username().equalsIgnoreCase(normalized)) {
                    continue;
                }
                if (!employee.active() || !passwords.verify(recoveryCode, employee.recoveryHash())) {
                    throw new IllegalArgumentException("Recovery code is incorrect.");
                }
                String nextRecovery = Validation.required(newRecoveryCode, "New recovery code");
                requireRecoveryLength(nextRecovery);
                employees.set(i, employee.withPasswordAndRecoveryHash(
                        passwords.hash(newPassword), passwords.hash(nextRecovery)));
                storage.writeList(Storage.EMPLOYEES, employees);
                auditQuietly("ACCOUNT_RECOVERED", normalized);
                return;
            }
            throw new IllegalArgumentException("Recovery code is incorrect.");
        }
    }

    public List<Employee> listEmployees() throws IOException {
        return storage.readList(Storage.EMPLOYEES, Employee.class);
    }

    private static void requireRecoveryLength(String recoveryCode) {
        if (recoveryCode.length() < 8) {
            throw new IllegalArgumentException("Recovery code must be at least 8 characters.");
        }
    }

    private void auditQuietly(String action, String username) {
        try {
            storage.appendEvent(Map.of(
                    "action", action,
                    "actor", username,
                    "timestamp", clock.instant().toString()));
        } catch (IOException ignored) {
            // The account change above already persisted; a lost audit
            // append must not turn a successful operation into a failure.
        }
    }
}
