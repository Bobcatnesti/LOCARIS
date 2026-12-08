package com.locaris.models;

import java.time.Instant;
import java.time.LocalDate;

public record Patient(
        String id,
        String patientNumber,
        String fullName,
        LocalDate dateOfBirth,
        String phone,
        String notes,
        Instant createdAt
) {
}
