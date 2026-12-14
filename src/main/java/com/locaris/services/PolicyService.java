package com.locaris.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Operational policy values stored in {@code config/policies.json}.
 *
 * <p>The file is plain JSON so an administrator can inspect it, but all edits
 * made through the application are validated, audited, and written atomically
 * by {@link Storage}. A missing, empty, or corrupt file is repaired with the
 * documented defaults instead of blocking startup.</p>
 */
public final class PolicyService {
    public static final String FILE = "policies.json";

    /**
     * Field groups for authorization (D8): operational fields may be
     * changed by an administrator or Records Officer; security fields
     * are administrator-only. All nine current policy fields are
     * operational; any future key defaults to security.
     */
    public enum PolicyGroup { OPERATIONAL, SECURITY }

    private static final java.util.Set<String> OPERATIONAL_KEYS = java.util.Set.of(
            "awaitingConfirmationDays", "missingAfterDays", "claimValidityDays",
            "archiveInactiveMonths", "reservationHoldHours", "reminderCooldownHours",
            "defaultCrampedAt", "defaultFullAt", "loanDays");

    /** Group of a policy key as used by {@link #values(Policies)}; unknown keys are security. */
    public static PolicyGroup groupOf(String key) {
        return OPERATIONAL_KEYS.contains(key) ? PolicyGroup.OPERATIONAL : PolicyGroup.SECURITY;
    }

    /** Policy values shared by the missing lifecycle, reservations, archive, and shelves. */
    public record Policies(
            int awaitingConfirmationDays,
            int missingAfterDays,
            int claimValidityDays,
            int archiveInactiveMonths,
            int reservationHoldHours,
            int reminderCooldownHours,
            int defaultCrampedAt,
            int defaultFullAt,
            int loanDays
    ) {
        /** Legacy 8-value construction defaults the loan period to 3 days. */
        public Policies(int awaitingConfirmationDays, int missingAfterDays, int claimValidityDays,
                        int archiveInactiveMonths, int reservationHoldHours, int reminderCooldownHours,
                        int defaultCrampedAt, int defaultFullAt) {
            this(awaitingConfirmationDays, missingAfterDays, claimValidityDays, archiveInactiveMonths,
                    reservationHoldHours, reminderCooldownHours, defaultCrampedAt, defaultFullAt, 3);
        }
    }

    private static final Policies DEFAULTS = new Policies(3, 7, 7, 6, 24, 24, 50, 60, 3);

    private final com.locaris.storage.RecordStore storage;
    private final Clock clock;
    private Policies cachedPolicies;
    private String cachedStamp;
    /** Last stamp-check time (render paths call load() many times per frame; stat syscalls dominate). */
    private long lastStampCheckNanos;

    public PolicyService(Storage storage) {
        this(storage, Clock.systemDefaultZone());
    }

    public PolicyService(Storage storage, Clock clock) {
        this((com.locaris.storage.RecordStore) storage, clock);
    }

    public PolicyService(com.locaris.storage.RecordStore storage, Clock clock) {
        this.storage = storage;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public Policies defaults() {
        return DEFAULTS;
    }

    /** Documented defaults for callers that do not need a storage-backed instance. */
    public static Policies defaultValues() {
        return DEFAULTS;
    }

    /**
     * Reads the current policies. Unknown or invalid individual fields fall
     * back to their default, and the repaired file is written back so the next
     * start is deterministic. A missing or unreadable file is recreated.
     */
    public Policies load() throws IOException {
        synchronized (storage) {
            return loadLocked();
        }
    }

    private Policies loadLocked() throws IOException {
        lastStampCheckNanos = System.nanoTime();
        // Null stamp = store cannot stamp config paths (e.g. remote
        // client, whose resolvePath is a client-local token): never
        // serve the cache then, or another client's edits go unseen.
        String stamp = storage.pathStamp(path());
        if (stamp != null && cachedPolicies != null && stamp.equals(cachedStamp)) {
            return cachedPolicies;
        }
        ObjectNode node;
        try {
            node = storage.readObject(path());
        } catch (IOException unreadable) {
            write(DEFAULTS);
            return DEFAULTS;
        }
        if (node.isEmpty()) {
            write(DEFAULTS);
            return DEFAULTS;
        }

        Policies loaded = new Policies(
                readInt(node, "awaitingConfirmationDays", DEFAULTS.awaitingConfirmationDays()),
                readInt(node, "missingAfterDays", DEFAULTS.missingAfterDays()),
                readInt(node, "claimValidityDays", DEFAULTS.claimValidityDays()),
                readInt(node, "archiveInactiveMonths", DEFAULTS.archiveInactiveMonths()),
                readInt(node, "reservationHoldHours", DEFAULTS.reservationHoldHours()),
                readInt(node, "reminderCooldownHours", DEFAULTS.reminderCooldownHours()),
                readInt(node, "defaultCrampedAt", DEFAULTS.defaultCrampedAt()),
                readInt(node, "defaultFullAt", DEFAULTS.defaultFullAt()),
                readInt(node, "loanDays", DEFAULTS.loanDays()));
        Policies repaired = repairRanges(loaded);
        if (!isValid(repaired)) {
            // Cross-field conflicts (e.g. missing-after <= awaiting): fall
            // back only the conflicting pair, preserving other customs.
            repaired = new Policies(DEFAULTS.awaitingConfirmationDays(), DEFAULTS.missingAfterDays(),
                    repaired.claimValidityDays(), repaired.archiveInactiveMonths(),
                    repaired.reservationHoldHours(), repaired.reminderCooldownHours(),
                    repaired.defaultCrampedAt(), repaired.defaultFullAt(), repaired.loanDays());
        }
        if (!isValid(repaired)) {
            repaired = DEFAULTS;
        }
        boolean repairedWritten = false;
        if (!repaired.equals(loaded) || node.size() != values(repaired).size()) {
            write(repaired);
            repairedWritten = true;
        }
        cachedPolicies = repaired;
        if (!repairedWritten) {
            // Cache the stamp captured BEFORE the read: a stamp taken after
            // reading could adopt an intervening write as if it were the
            // content just read (poisoned cache until the file changes again).
            cachedStamp = stamp;
        }
        return repaired;
    }

    /**
     * Convenience for render paths that must never fail because of config IO.
     * Render-only TTL (G6d optimization): within 100ms of the last stamp
     * check, the cached policies are served without stat syscalls — render
     * paths call this many times per frame. {@link #load()} always rechecks
     * the stamp, so correctness paths never see TTL staleness; unstamped
     * stores (cachedStamp == null) never take the TTL shortcut either.
     */
    public Policies loadOrDefaults() {
        synchronized (storage) {
            if (cachedPolicies != null && cachedStamp != null
                    && System.nanoTime() - lastStampCheckNanos < 100_000_000L) {
                return cachedPolicies;
            }
        }
        try {
            return load();
        } catch (IOException failure) {
            // Render paths still get defaults, but a persistent IO failure
            // must be diagnosable from the log instead of silently ignored.
            Logs.error("Failed to load policies; using defaults", failure);
            return DEFAULTS;
        }
    }

    /**
     * Applies an administrator or Records Officer edit and audits every changed
     * value individually so the history can be reconstructed.
     */
    public Policies update(Employee actor, Policies requested) throws IOException {
        synchronized (storage) {
            return updateLocked(actor, requested);
        }
    }

    private Policies updateLocked(Employee actor, Policies requested) throws IOException {
        // Re-read the actor from storage: a login-time snapshot must not keep
        // policy rights after the account was demoted or deactivated.
        String actorName = actor == null ? null : actor.username();
        Employee fresh = actorName == null ? null : storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .filter(Employee::active)
                .filter(employee -> employee.username().equalsIgnoreCase(actorName))
                .findFirst().orElse(null);
        if (fresh == null || !Roles.canManageOperationalPolicies(fresh)) {
            throw new SecurityException("Only an administrator or Records Officer may change policies.");
        }
        actor = fresh;
        validate(requested);
        Policies current = load();
        if (current.equals(requested)) {
            return current;
        }
        Map<String, Integer> before = values(current);
        Map<String, Integer> after = values(requested);
        // D8: a non-administrator may change operational fields only.
        // No security fields exist yet (groupOf defaults unknown keys to
        // security), so this rejects nothing today but keeps the split
        // enforced in the service if a security field is ever added.
        if (!Roles.canManageSecurityPolicies(fresh)) {
            boolean touchesSecurity = after.entrySet().stream()
                    .anyMatch(entry -> groupOf(entry.getKey()) == PolicyGroup.SECURITY
                            && !java.util.Objects.equals(entry.getValue(), before.get(entry.getKey())));
            if (touchesSecurity) {
                throw new SecurityException("Only an administrator may change security policies.");
            }
        }
        write(requested);
        for (Map.Entry<String, Integer> entry : after.entrySet()) {
            Integer oldValue = before.get(entry.getKey());
            if (oldValue == null || oldValue.equals(entry.getValue())) {
                continue;
            }
            Map<String, String> event = new LinkedHashMap<>();
            event.put("action", "POLICY_UPDATED");
            event.put("policy", entry.getKey());
            event.put("oldValue", String.valueOf(oldValue));
            event.put("newValue", String.valueOf(entry.getValue()));
            event.put("actor", actor.username());
            event.put("at", clock.instant().toString());
            try {
                storage.appendEvent(event);
            } catch (IOException auditFailure) {
                // The policy itself is already persisted; a lost audit
                // append must not turn a successful update into a failure.
                Logs.error("Failed to audit policy change for " + entry.getKey(), auditFailure);
            }
        }
        return requested;
    }

    /**
     * Replaces individually out-of-range values with their defaults so one
     * bad value cannot wipe every custom policy (which full-reset loading
     * previously did). Cross-field conflicts are handled by the caller.
     */
    private static Policies repairRanges(Policies policies) {
        int cramped = policies.defaultCrampedAt() >= 1
                ? policies.defaultCrampedAt() : DEFAULTS.defaultCrampedAt();
        int full = policies.defaultFullAt() > cramped
                ? policies.defaultFullAt() : DEFAULTS.defaultFullAt();
        if (full <= cramped) {
            cramped = DEFAULTS.defaultCrampedAt();
            full = DEFAULTS.defaultFullAt();
        }
        return new Policies(
                policies.awaitingConfirmationDays() >= 1
                        ? policies.awaitingConfirmationDays() : DEFAULTS.awaitingConfirmationDays(),
                policies.missingAfterDays() >= 1
                        ? policies.missingAfterDays() : DEFAULTS.missingAfterDays(),
                policies.claimValidityDays() >= 1
                        ? policies.claimValidityDays() : DEFAULTS.claimValidityDays(),
                policies.archiveInactiveMonths() >= 1 && policies.archiveInactiveMonths() <= 120
                        ? policies.archiveInactiveMonths() : DEFAULTS.archiveInactiveMonths(),
                policies.reservationHoldHours() >= 1 && policies.reservationHoldHours() <= 720
                        ? policies.reservationHoldHours() : DEFAULTS.reservationHoldHours(),
                policies.reminderCooldownHours() >= 1 && policies.reminderCooldownHours() <= 168
                        ? policies.reminderCooldownHours() : DEFAULTS.reminderCooldownHours(),
                cramped, full,
                policies.loanDays() >= 1 && policies.loanDays() <= 365
                        ? policies.loanDays() : DEFAULTS.loanDays());
    }

    public static void validate(Policies policies) {
        require(policies.awaitingConfirmationDays() >= 1,
                "Awaiting-confirmation days must be at least 1.");
        require(policies.missingAfterDays() > policies.awaitingConfirmationDays(),
                "Missing-after days must be greater than the awaiting-confirmation stage.");
        require(policies.claimValidityDays() >= 1,
                "Claim validity days must be at least 1.");
        require(policies.archiveInactiveMonths() >= 1 && policies.archiveInactiveMonths() <= 120,
                "Archive inactivity must be between 1 and 120 months.");
        require(policies.reservationHoldHours() >= 1 && policies.reservationHoldHours() <= 720,
                "Reservation hold must be between 1 and 720 hours.");
        require(policies.reminderCooldownHours() >= 1 && policies.reminderCooldownHours() <= 168,
                "Reminder cooldown must be between 1 and 168 hours.");
        require(policies.defaultCrampedAt() >= 1,
                "Default cramped threshold must be at least 1.");
        require(policies.defaultFullAt() > policies.defaultCrampedAt(),
                "Default full threshold must be greater than the cramped threshold.");
        require(policies.loanDays() >= 1 && policies.loanDays() <= 365,
                "Loan period must be between 1 and 365 days.");
    }

    public static boolean isValid(Policies policies) {
        try {
            validate(policies);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static int readInt(ObjectNode node, String key, int fallback) {
        JsonNode value = node.get(key);
        if (value != null && value.isIntegralNumber() && value.canConvertToInt()) {
            return value.asInt();
        }
        return fallback;
    }

    private static Map<String, Integer> values(Policies policies) {
        Map<String, Integer> values = new LinkedHashMap<>();
        values.put("awaitingConfirmationDays", policies.awaitingConfirmationDays());
        values.put("missingAfterDays", policies.missingAfterDays());
        values.put("claimValidityDays", policies.claimValidityDays());
        values.put("archiveInactiveMonths", policies.archiveInactiveMonths());
        values.put("reservationHoldHours", policies.reservationHoldHours());
        values.put("reminderCooldownHours", policies.reminderCooldownHours());
        values.put("defaultCrampedAt", policies.defaultCrampedAt());
        values.put("defaultFullAt", policies.defaultFullAt());
        values.put("loanDays", policies.loanDays());
        return values;
    }

    private void write(Policies policies) throws IOException {
        ObjectNode node = storage.mapper().createObjectNode();
        values(policies).forEach(node::put);
        // Cache the pre-write stamp, never a post-write one: a stamp taken
        // after writing could adopt an intervening writer's content as ours.
        // The pre-write stamp simply forces one re-read on the next load.
        String stampBeforeWrite = storage.pathStamp(path());
        storage.writeJson(path(), node);
        cachedPolicies = policies;
        cachedStamp = stampBeforeWrite;
    }

    private Path path() {
        return storage.resolvePath("config", FILE);
    }
}
