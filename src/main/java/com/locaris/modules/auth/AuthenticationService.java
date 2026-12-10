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
import java.util.Optional;

public class AuthenticationService {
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
        return storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .filter(Employee::active)
                .filter(employee -> employee.username().equalsIgnoreCase(normalized))
                .filter(employee -> passwords.verify(password, employee.passwordHash()))
                .findFirst();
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
        if (storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .anyMatch(employee -> employee.username().equalsIgnoreCase(normalized))) {
            throw new IllegalArgumentException("Username " + normalized + " is already registered.");
        }
        Employee employee = new Employee(UuidGenerator.generateV7().toString(), normalized,
                displayName.trim(), normalizedRole, "", "", "", false, "", null,
                passwords.hash(password), passwords.hash(recovery), Instant.now(clock), true);
        List<Employee> employees = new ArrayList<>(storage.readList(Storage.EMPLOYEES, Employee.class));
        employees.add(employee);
        storage.writeList(Storage.EMPLOYEES, employees);
        return employee;
    }

    public void recover(String username, String recoveryCode, String newPassword) throws IOException {
        String normalized = Validation.required(username, "Username").toLowerCase(Locale.ROOT);
        List<Employee> employees = new ArrayList<>(storage.readList(Storage.EMPLOYEES, Employee.class));
        for (int i = 0; i < employees.size(); i++) {
            Employee employee = employees.get(i);
            if (employee.username().equalsIgnoreCase(normalized)) {
                if (!passwords.verify(recoveryCode, employee.recoveryHash())) {
                    throw new IllegalArgumentException("Recovery code is incorrect.");
                }
                employees.set(i, employee.withPasswordHash(passwords.hash(newPassword)));
                storage.writeList(Storage.EMPLOYEES, employees);
                return;
            }
        }
        throw new IllegalArgumentException("Account not found.");
    }

    public List<Employee> listEmployees() throws IOException {
        return storage.readList(Storage.EMPLOYEES, Employee.class);
    }
}
