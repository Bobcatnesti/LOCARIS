package com.locaris.modules.auth;

import com.locaris.services.EmployeeService;

import java.io.IOException;

public class EmployeeInitializer {
    private EmployeeInitializer() {
    }

    /**
     * Bootstraps the first administrator. Later accounts are created by an
     * administrator through {@link EmployeeService}.
     */
    public static void ensureDefaultEmployee(EmployeeService employees) throws IOException {
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
    }
}
