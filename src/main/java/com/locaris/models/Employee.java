package com.locaris.models;

import java.time.Instant;

public record Employee(
        String id,
        String username,
        String displayName,
        String role,
        String passwordHash,
        String recoveryHash,
        Instant createdAt,
        boolean active
) {
}
