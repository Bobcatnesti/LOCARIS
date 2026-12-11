package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.Notification;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * In-app notifications. Reminders never leave the workstation: they are stored
 * in {@code records/notifications.json} and shown in the signed-in user's
 * inbox. One reminder per folder and type per day is enforced here.
 */
public final class NotificationService {
    public static final String REMINDER = "REMINDER";
    public static final String AWAITING_CONFIRMATION = "AWAITING_CONFIRMATION";
    public static final String MISSING = "MISSING";
    public static final String CLAIM_RECORDED = "CLAIM_RECORDED";
    public static final String CLAIM_EXPIRED = "CLAIM_EXPIRED";
    public static final String FOUND = "FOUND";
    public static final String REQUEST_READY = "REQUEST_READY";
    public static final String REQUEST_UNAVAILABLE = "REQUEST_UNAVAILABLE";
    public static final String REQUEST_FULFILLED = "REQUEST_FULFILLED";
    public static final String REQUEST_CANCELLED = "REQUEST_CANCELLED";
    public static final String RESERVATION_READY = "RESERVATION_READY";
    public static final String RESERVATION_EXPIRING = "RESERVATION_EXPIRING";
    public static final String RESERVATION_EXPIRED = "RESERVATION_EXPIRED";
    public static final String HOLD_RELEASED = "HOLD_RELEASED";

    private final RecordStore storage;
    private final AuthorizationService authorization;
    private final Clock clock;

    public NotificationService(RecordStore storage) {
        this(storage, Clock.systemDefaultZone());
    }

    public NotificationService(RecordStore storage, Clock clock) {
        this.storage = storage;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public List<Notification> list() throws IOException {
        return storage.readList(Storage.NOTIFICATIONS, Notification.class).stream()
                .sorted(Comparator.comparing(Notification::createdAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .toList();
    }

    public List<Notification> inbox(Employee recipient) throws IOException {
        if (recipient == null) return List.of();
        return list().stream()
                .filter(notification -> notification.recipientEmployeeId().equals(recipient.id()))
                .toList();
    }

    public List<Notification> unread(Employee recipient) throws IOException {
        return inbox(recipient).stream().filter(Notification::unread).toList();
    }

    public int unreadCount(Employee recipient) throws IOException {
        return unread(recipient).size();
    }

    /**
     * System-internal send: no actor authorization is performed here.
     * Callers (MissingService, RequestService) authorize the acting user
     * before invoking this; never call it directly on behalf of a user
     * whose permissions have not been checked.
     */
    public Notification send(String recipientEmployeeId, String type, String folderNumber, String message)
            throws IOException {
        synchronized (storage) {
            return sendLocked(recipientEmployeeId, type, folderNumber, message);
        }
    }

    /**
     * System-internal batch send (see {@link #send}): no actor authorization
     * is performed here; callers authorize first. Persists many
     * already-constructed notifications with one file write. Null elements
     * and blank recipient/type/message entries are skipped rather than
     * persisted, so a bad batch can never poison the file.
     */
    public void sendAll(java.util.Collection<Notification> toSend) throws IOException {
        synchronized (storage) {
            if (toSend == null || toSend.isEmpty()) {
                return;
            }
            List<Notification> valid = new ArrayList<>();
            int skipped = 0;
            for (Notification notification : toSend) {
                if (notification != null
                        && !notification.recipientEmployeeId().isBlank()
                        && !notification.type().isBlank()
                        && !notification.message().isBlank()) {
                    valid.add(notification);
                } else {
                    skipped++;
                }
            }
            if (skipped > 0) {
                Logs.error("Dropped " + skipped + " invalid notification(s) in batch send", null);
            }
            if (valid.isEmpty()) {
                return;
            }
            List<Notification> notifications = new ArrayList<>(list());
            notifications.addAll(valid);
            storage.writeList(Storage.NOTIFICATIONS, notifications);
        }
    }

    /**
     * System-internal removal (see {@link #send}): no actor authorization is
     * performed here. Removes one notification by ID (compensation for a
     * failed follow-up write).
     */
    public void delete(String notificationId) throws IOException {
        synchronized (storage) {
            List<Notification> notifications = new ArrayList<>(list());
            boolean removed = notifications.removeIf(notification -> notification != null
                    && notification.id().equals(notificationId));
            if (removed) {
                storage.writeList(Storage.NOTIFICATIONS, notifications);
            }
        }
    }

    private Notification sendLocked(String recipientEmployeeId, String type, String folderNumber, String message)
            throws IOException {
        Notification notification = new Notification(UuidGenerator.generateV7().toString(),
                Validation.required(recipientEmployeeId, "Recipient employee ID"),
                Validation.required(type, "Notification type"),
                Validation.optional(folderNumber),
                Validation.required(message, "Notification message"),
                clock.instant(), null);
        List<Notification> notifications = new ArrayList<>(list());
        notifications.add(notification);
        storage.writeList(Storage.NOTIFICATIONS, notifications);
        return notification;
    }

    /** Unsorted backing read for membership checks; {@link #list()} sorts for display. */
    private List<Notification> all() throws IOException {
        return storage.readList(Storage.NOTIFICATIONS, Notification.class);
    }

    // Stamp-validated dedupe indexes: lifecycle passes ask sentToday() once
    // per recipient per folder, so rescanning (and formerly re-sorting) the
    // whole notification list per question dominated startup at demo scale.
    // The index rebuilds only when the notifications file stamp changes.
    private String indexStamp;
    private java.util.Set<String> sentAnyRecipientIndex = java.util.Set.of();
    private java.util.Set<String> sentByRecipientIndex = java.util.Set.of();
    private java.util.Map<String, Instant> lastReminderIndex = java.util.Map.of();

    private synchronized void ensureIndex() throws IOException {
        String stamp = storage.recordStamp(Storage.NOTIFICATIONS);
        if (stamp != null && stamp.equals(indexStamp)) {
            return;
        }
        java.util.Set<String> anyRecipient = new java.util.HashSet<>();
        java.util.Set<String> byRecipient = new java.util.HashSet<>();
        java.util.Map<String, Instant> reminders = new java.util.HashMap<>();
        for (Notification notification : all()) {
            if (notification == null || notification.createdAt() == null) {
                continue;
            }
            String folderKey = notification.folderNumber().toUpperCase(java.util.Locale.ROOT);
            String date = LocalDate.ofInstant(notification.createdAt(), clock.getZone()).toString();
            anyRecipient.add(folderKey + "|" + notification.type() + "|" + date);
            byRecipient.add(folderKey + "|" + notification.type() + "|"
                    + notification.recipientEmployeeId() + "|" + date);
            if (REMINDER.equals(notification.type())) {
                reminders.merge(folderKey, notification.createdAt(), (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        sentAnyRecipientIndex = anyRecipient;
        sentByRecipientIndex = byRecipient;
        lastReminderIndex = reminders;
        indexStamp = stamp;
    }

    /** True when any notification of this type for this folder was sent today. */
    public boolean sentToday(String folderNumber, String type) throws IOException {
        if (folderNumber == null || type == null) {
            return false;
        }
        ensureIndex();
        return sentAnyRecipientIndex.contains(folderNumber.toUpperCase(java.util.Locale.ROOT)
                + "|" + type + "|" + LocalDate.now(clock));
    }

    public boolean sentToday(String folderNumber, String type, String recipientEmployeeId) throws IOException {
        if (folderNumber == null || type == null || recipientEmployeeId == null) {
            return false;
        }
        ensureIndex();
        return sentByRecipientIndex.contains(folderNumber.toUpperCase(java.util.Locale.ROOT)
                + "|" + type + "|" + recipientEmployeeId + "|" + LocalDate.now(clock));
    }

    /** Most recent reminder sent for a folder, used by the missing dashboard. */
    public Optional<Instant> lastReminder(String folderNumber) throws IOException {
        if (folderNumber == null) {
            return Optional.empty();
        }
        ensureIndex();
        return Optional.ofNullable(
                lastReminderIndex.get(folderNumber.toUpperCase(java.util.Locale.ROOT)));
    }

    /**
     * Marks one of the recipient's notifications read. The recipient is
     * re-read from storage and must still be active — a login-time
     * snapshot keeps no rights after mid-session deactivation.
     */
    public Notification markRead(Employee recipient, String notificationId) throws IOException {
        synchronized (storage) {
            return markReadLocked(recipient, notificationId);
        }
    }

    private Notification markReadLocked(Employee recipient, String notificationId) throws IOException {
        Employee freshRecipient = requireFreshRecipient(recipient);
        List<Notification> notifications = new ArrayList<>(list());
        for (int i = 0; i < notifications.size(); i++) {
            Notification notification = notifications.get(i);
            if (!notification.id().equals(notificationId)) continue;
            if (!notification.recipientEmployeeId().equals(freshRecipient.id())) {
                throw new SecurityException("This notification belongs to another account.");
            }
            if (!notification.unread()) return notification;
            Notification read = notification.markedRead(clock.instant());
            notifications.set(i, read);
            storage.writeList(Storage.NOTIFICATIONS, notifications);
            return read;
        }
        throw new IllegalArgumentException("Notification was not found.");
    }

    /**
     * Marks all of the recipient's unread notifications read, under the
     * same fresh-recipient requirement as {@link #markRead}.
     */
    public int markAllRead(Employee recipient) throws IOException {
        synchronized (storage) {
            return markAllReadLocked(recipient);
        }
    }

    private int markAllReadLocked(Employee recipient) throws IOException {
        Employee freshRecipient = requireFreshRecipient(recipient);
        List<Notification> notifications = new ArrayList<>(list());
        Instant now = clock.instant();
        int changed = 0;
        for (int i = 0; i < notifications.size(); i++) {
            Notification notification = notifications.get(i);
            if (notification.recipientEmployeeId().equals(freshRecipient.id()) && notification.unread()) {
                notifications.set(i, notification.markedRead(now));
                changed++;
            }
        }
        if (changed > 0) storage.writeList(Storage.NOTIFICATIONS, notifications);
        return changed;
    }

    /**
     * Re-reads the recipient from storage and requires the account to be
     * active, mirroring {@link AuthorizationService#requireActive}: the
     * passed Employee is a login-time snapshot and must not keep mutation
     * rights after the account was deactivated mid-session. The fresh
     * record's ID (not the snapshot's) is used for ownership checks.
     */
    private Employee requireFreshRecipient(Employee recipient) throws IOException {
        if (recipient == null) {
            throw new IllegalArgumentException("Recipient is required.");
        }
        return authorization.requireActive(recipient.username());
    }

    public Optional<Notification> findById(String notificationId) throws IOException {
        return list().stream().filter(notification -> notification.id().equals(notificationId)).findFirst();
    }
}
