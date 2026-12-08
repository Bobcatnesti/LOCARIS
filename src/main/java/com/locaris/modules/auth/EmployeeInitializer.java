package com.locaris.modules.auth;

import java.io.IOException;

public class EmployeeInitializer {
    private EmployeeInitializer() {
    }

    public static void ensureDefaultEmployee(AuthenticationService authentication) throws IOException {
        if (authentication.listEmployees().isEmpty()) {
            authentication.register("admin", "Records Administrator", "Administrator",
                    "admin123", "LOCARIS1");
        }
    }
}
