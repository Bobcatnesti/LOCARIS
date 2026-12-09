package com.locaris.acceptance;

import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.services.EmployeeService;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Shared disposable environment for acceptance tests.
 *
 * <p>Every instance owns its own temporary data directory and deterministic
 * clock, so tests can move through overdue, missing, reservation, and archive
 * boundaries without sleeping.</p>
 */
public final class TestWorld implements AutoCloseable {
    public final Path dataDir;
    public final MutableClock clock;
    public final Storage storage;
    public final AuthenticationService authentication;
    public final EmployeeService employees;

    public TestWorld(Path dataDir) throws IOException {
        this(dataDir, Instant.parse("2026-01-05T09:00:00Z"));
    }

    public TestWorld(Path dataDir, Instant start) throws IOException {
        this.dataDir = dataDir;
        this.clock = new MutableClock(start);
        this.storage = new Storage(dataDir);
        this.storage.initialize();
        this.authentication = new AuthenticationService(storage);
        this.employees = new EmployeeService(storage, null, clock);
    }

    public Employee bootstrapAdmin() throws IOException {
        return employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
    }

    public Employee signUp(String username, String displayName, String role, String password,
                           String recoveryCode) throws IOException {
        return authentication.register(username, displayName, role, password, recoveryCode);
    }

    @Override
    public void close() {
        // The temporary directory is owned by JUnit's @TempDir.
    }
}
