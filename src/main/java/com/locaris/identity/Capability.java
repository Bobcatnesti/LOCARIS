package com.locaris.identity;

import com.locaris.models.Employee;

import java.util.EnumSet;
import java.util.Set;

/**
 * UI-facing capabilities derived from the canonical {@link Roles}
 * predicates. The TUI uses these to build each role's workspace (menu,
 * shortcuts, hints, dashboard cards); services remain the mutation
 * authority and re-check their own rules on every call.
 */
public enum Capability {
    MANAGE_EMPLOYEES,
    MANAGE_FOLDERS,
    ARCHIVE,
    OPERATIONAL_POLICIES,
    SECURITY_POLICIES,
    HANDLE_MISSING,
    MARK_FOUND,
    CHECKOUT,
    REQUEST_SELF,
    REQUEST_FOR_OTHERS,
    WORK_QUEUE,
    RELEASE_HOLD,
    VIEW_SYNC_STATUS;

    /** The capabilities {@code employee} holds under the current {@link Roles} rules. */
    public static Set<Capability> of(Employee employee) {
        EnumSet<Capability> held = EnumSet.noneOf(Capability.class);
        for (Capability capability : values()) {
            if (capability.allows(employee)) {
                held.add(capability);
            }
        }
        return held;
    }

    public boolean allows(Employee employee) {
        if (employee == null) {
            return false;
        }
        return switch (this) {
            case MANAGE_EMPLOYEES -> Roles.canManageEmployees(employee);
            case MANAGE_FOLDERS -> Roles.canManageFolders(employee);
            case ARCHIVE -> Roles.canArchive(employee);
            case OPERATIONAL_POLICIES -> Roles.canManageOperationalPolicies(employee);
            case SECURITY_POLICIES -> Roles.canManageSecurityPolicies(employee);
            case HANDLE_MISSING -> Roles.canHandleMissing(employee);
            case MARK_FOUND -> Roles.canMarkFound(employee);
            case CHECKOUT -> Roles.canCheckout(employee);
            case REQUEST_SELF -> Roles.canCreateRequests(employee) && Roles.isValid(employee.role());
            case REQUEST_FOR_OTHERS -> Roles.canCreateRequestsForOthers(employee);
            case WORK_QUEUE -> Roles.canWorkQueue(employee);
            case RELEASE_HOLD -> Roles.canReleaseHold(employee);
            case VIEW_SYNC_STATUS -> Roles.isAdmin(employee) || Roles.isRecordsOfficer(employee);
        };
    }
}
