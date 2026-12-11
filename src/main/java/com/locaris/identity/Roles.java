package com.locaris.identity;

import com.locaris.models.Employee;

import java.util.List;
import java.util.Locale;

/** Canonical role names and the permission rules shared by services and the TUI. */
public final class Roles {
    public static final String ADMIN = "Administrator";
    public static final String RECORDS_OFFICER = "Records Officer";
    public static final String CLERK = "Clerk";
    public static final String DOCTOR = "Doctor";
    public static final String NURSE = "Nurse";
    public static final String RECEPTIONIST = "Receptionist";

    public static final List<String> ALL = List.of(
            ADMIN, RECORDS_OFFICER, CLERK, DOCTOR, NURSE, RECEPTIONIST);

    private Roles() {
    }

    /**
     * Maps common spellings and legacy titles onto the canonical role list.
     * Unknown roles are returned trimmed so older data stays readable.
     */
    public static String normalize(String role) {
        String value = role == null ? "" : role.trim();
        String key = value.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ')
                .replaceAll("\\s+", " ").trim();
        return switch (key) {
            case "admin", "administrator", "system administrator" -> ADMIN;
            case "officer", "records officer", "record officer", "records admin" -> RECORDS_OFFICER;
            case "clerk", "records clerk", "record clerk", "front desk clerk" -> CLERK;
            case "doctor", "physician", "dr" -> DOCTOR;
            case "nurse", "staff nurse" -> NURSE;
            case "receptionist", "reception", "front desk", "front desk officer" -> RECEPTIONIST;
            default -> value;
        };
    }

    public static boolean isValid(String role) {
        return ALL.contains(normalize(role));
    }

    public static boolean isAdmin(Employee employee) {
        return employee != null && ADMIN.equals(normalize(employee.role()));
    }

    public static boolean isRecordsOfficer(Employee employee) {
        return employee != null && RECORDS_OFFICER.equals(normalize(employee.role()));
    }

    public static boolean isDoctor(Employee employee) {
        return employee != null && DOCTOR.equals(normalize(employee.role()));
    }

    public static boolean isNurse(Employee employee) {
        return employee != null && NURSE.equals(normalize(employee.role()));
    }

    /** Clinical staff must be verified before they can take custody of a folder. */
    public static boolean requiresVerification(String role) {
        String normalized = normalize(role);
        return DOCTOR.equals(normalized) || NURSE.equals(normalized);
    }

    /** Only doctors need a schedule recorded for verification. */
    public static boolean requiresSchedule(String role) {
        return DOCTOR.equals(normalize(role));
    }

    public static boolean canManageEmployees(Employee actor) {
        return isAdmin(actor);
    }

    public static boolean canManageOperationalPolicies(Employee actor) {
        return isAdmin(actor) || isRecordsOfficer(actor);
    }

    public static boolean canManageSecurityPolicies(Employee actor) {
        return isAdmin(actor);
    }

    public static boolean canManageFolders(Employee actor) {
        return isAdmin(actor) || isRecordsOfficer(actor) || (actor != null && CLERK.equals(normalize(actor.role())));
    }

    public static boolean canArchive(Employee actor) {
        return isAdmin(actor) || isRecordsOfficer(actor);
    }

    public static boolean canHandleMissing(Employee actor) {
        if (actor == null) {
            return false;
        }
        String role = normalize(actor.role());
        return ADMIN.equals(role) || RECORDS_OFFICER.equals(role)
                || CLERK.equals(role) || RECEPTIONIST.equals(role);
    }

    /** A found folder is returned to the shelf by reception or Records. */
    public static boolean canMarkFound(Employee actor) {
        if (actor == null) {
            return false;
        }
        String role = normalize(actor.role());
        return ADMIN.equals(role) || RECORDS_OFFICER.equals(role) || RECEPTIONIST.equals(role);
    }

    public static boolean canCheckout(Employee employee) {
        if (employee == null || !employee.active()) {
            return false;
        }
        // Unknown/legacy roles fail closed: only the known roles may borrow.
        if (!isValid(employee.role())) {
            return false;
        }
        return !requiresVerification(employee.role()) || employee.verified();
    }

    /** Every active staff member may request a folder for themselves. */
    public static boolean canCreateRequests(Employee employee) {
        return employee != null && employee.active();
    }

    /** Reception and Admin may create a request on another employee's behalf. */
    public static boolean canCreateRequestsForOthers(Employee actor) {
        if (actor == null) {
            return false;
        }
        String role = normalize(actor.role());
        return ADMIN.equals(role) || RECEPTIONIST.equals(role);
    }

    /** Queue workers can fulfill or cancel requests other than their own. */
    public static boolean canWorkQueue(Employee actor) {
        // canHandleMissing already includes the Records Officer role.
        return canHandleMissing(actor);
    }

    /** Only Records and Admin may release a reservation hold early. */
    public static boolean canReleaseHold(Employee actor) {
        return isAdmin(actor) || isRecordsOfficer(actor);
    }
}
