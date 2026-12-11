package com.locaris.models;

import java.time.Instant;

/**
 * A hospital employee account.
 *
 * <p>Hospital ID is the verified employee identifier checked against the
 * physical ID at hiring. It is deliberately separate from the login username.
 * Legacy records created before identity verification existed deserialize with
 * blank identity fields and {@code verified = false}.</p>
 */
public record Employee(
        String id,
        String username,
        String displayName,
        String role,
        String hospitalId,
        String department,
        String schedule,
        boolean verified,
        String verifiedBy,
        Instant verifiedAt,
        String passwordHash,
        String recoveryHash,
        Instant createdAt,
        boolean active
) {
    public Employee {
        id = id == null ? "" : id;
        username = username == null ? "" : username;
        displayName = displayName == null ? "" : displayName;
        role = role == null ? "" : role;
        hospitalId = hospitalId == null ? "" : hospitalId;
        department = department == null ? "" : department;
        schedule = schedule == null ? "" : schedule;
        verifiedBy = verifiedBy == null ? "" : verifiedBy;
        passwordHash = passwordHash == null ? "" : passwordHash;
        recoveryHash = recoveryHash == null ? "" : recoveryHash;
    }

    public Employee withProfile(String nextDisplayName, String nextRole, String nextHospitalId,
                                String nextDepartment, String nextSchedule, boolean nextActive) {
        return new Employee(id, username, nextDisplayName, nextRole, nextHospitalId, nextDepartment,
                nextSchedule, verified, verifiedBy, verifiedAt, passwordHash, recoveryHash, createdAt,
                nextActive);
    }

    public Employee withVerified(String actor, Instant at) {
        return new Employee(id, username, displayName, role, hospitalId, department, schedule, true,
                actor == null ? "" : actor, at, passwordHash, recoveryHash, createdAt, active);
    }

    public Employee withPasswordHash(String nextPasswordHash) {
        return new Employee(id, username, displayName, role, hospitalId, department, schedule, verified,
                verifiedBy, verifiedAt, nextPasswordHash, recoveryHash, createdAt, active);
    }

    /** Replaces both secrets, used when account recovery rotates the recovery code. */
    public Employee withPasswordAndRecoveryHash(String nextPasswordHash, String nextRecoveryHash) {
        return new Employee(id, username, displayName, role, hospitalId, department, schedule, verified,
                verifiedBy, verifiedAt, nextPasswordHash, nextRecoveryHash, createdAt, active);
    }

    public boolean isActive() {
        return active;
    }
}
