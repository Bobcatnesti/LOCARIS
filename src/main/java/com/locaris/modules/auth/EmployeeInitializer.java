package com.locaris.modules.auth;

import com.locaris.identity.Roles;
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
        // envOrDefault falls back per-var on null-or-blank, so either var
        // being unset/blank means a default credential is in use.
        boolean usesDefaultCredentials = isUnset("LOCARIS_ADMIN_PASSWORD")
                || isUnset("LOCARIS_ADMIN_RECOVERY_CODE");
        // Mirror ensureBootstrapAdmin's selection-by-role (EmployeeService
        // is not ours to change): if an administrator already exists the
        // bootstrap creates nothing, so the default-credentials warning
        // must not fire on every later launch.
        boolean adminAlreadyExists = employees.list().stream().anyMatch(Roles::isAdmin);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", password, recoveryCode);
        if (usesDefaultCredentials && !adminAlreadyExists) {
            Logs.log("Bootstrap administrator uses the documented default credentials; "
                    + "change the password and rotate the recovery code immediately after first sign-in.");
        }
    }

    private static boolean isUnset(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank();
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        // Trim like every other credential input: an env value with
        // surrounding whitespace would otherwise hash a password the
        // (trimming) sign-in form can never reproduce.
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
