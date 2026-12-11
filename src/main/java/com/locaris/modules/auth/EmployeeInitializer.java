package com.locaris.modules.auth;

import com.locaris.modules.Logs;
import com.locaris.services.EmployeeService;

import java.io.IOException;

public class EmployeeInitializer {
    private EmployeeInitializer() {
    }

    /**
     * Bootstraps the first administrator. Later accounts are created by an
     * administrator through {@link EmployeeService}. The initial password
     * and recovery code default to the documented starter values but can be
     * overridden with {@code LOCARIS_ADMIN_PASSWORD} /
     * {@code LOCARIS_ADMIN_RECOVERY_CODE} before the first launch.
     */
    public static void ensureDefaultEmployee(EmployeeService employees) throws IOException {
        String password = envOrDefault("LOCARIS_ADMIN_PASSWORD", "admin123");
        String recoveryCode = envOrDefault("LOCARIS_ADMIN_RECOVERY_CODE", "LOCARIS1");
        if (System.getenv("LOCARIS_ADMIN_PASSWORD") == null
                && System.getenv("LOCARIS_ADMIN_RECOVERY_CODE") == null) {
            Logs.log("Bootstrap administrator uses the documented default credentials; "
                    + "change the password and rotate the recovery code immediately after first sign-in.");
        }
        employees.ensureBootstrapAdmin("admin", "Records Administrator", password, recoveryCode);
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
