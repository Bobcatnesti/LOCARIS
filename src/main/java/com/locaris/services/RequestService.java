package com.locaris.services;

import com.locaris.identity.Roles;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.RequestPriority;
import com.locaris.models.RequestStatus;
import com.locaris.models.LogEntry;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Request queue and reservation holds.
 *
 * <p>Requests are ordered by urgency (Emergency, Urgent, Routine) and then by
 * creation time. When a requested folder is on the shelf, the first request is
 * promoted to Ready or Reserved depending on its reserve-on-return flag. When
 * a borrowed folder is returned, {@link #refresh()} performs the same
 * promotion. Holds expire after the policy period and the next request is
 * promoted. Every mutation is audited.</p>
 */
public final class RequestService implements CirculationService.RequestHook {
    private static final Comparator<FolderRequest> QUEUE_ORDER =
            Comparator.comparingInt((FolderRequest request) -> request.priority().rank())
                    .thenComparing(FolderRequest::createdAt,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(FolderRequest::id);

    private final RecordStore storage;
    private final ArchiveService archive;
    private final PolicyService policies;
    private final NotificationService notifications;
    private final AuthorizationService authorization;
    private final Clock clock;

    public RequestService(RecordStore storage, ArchiveService archive, PolicyService policies,
                          NotificationService notifications, Clock clock) {
        this.storage = storage;
        this.archive = archive;
        this.policies = policies;
        this.notifications = notifications;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public List<FolderRequest> list() throws IOException {
        return storage.readList(Storage.REQUESTS, FolderRequest.class);
    }

    /** Active requests in fulfillment order. */
    public List<FolderRequest> queue() throws IOException {
        return list().stream().filter(FolderRequest::active).sorted(QUEUE_ORDER).toList();
    }

    /**
     * Role-scoped queue for display (D10): queue workers see the full
     * queue; everyone else (Doctor/Nurse) sees only their own requests.
     */
    public List<FolderRequest> queueFor(Employee actor) throws IOException {
        List<FolderRequest> queue = queue();
        if (actor != null && Roles.canWorkQueue(actor)) {
            return queue;
        }
        if (actor == null) {
            // Fail closed: no actor, no rows (internal callers use queue()).
            return List.of();
        }
        return queue.stream()
                .filter(request -> actor.id().equals(request.requesterEmployeeId()))
                .toList();
    }

    /** Active first, then history, all in queue order. */
    public List<FolderRequest> display() throws IOException {
        List<FolderRequest> requests = new ArrayList<>(list());
        requests.sort(Comparator.comparing((FolderRequest request) -> !request.active())
                .thenComparing(QUEUE_ORDER));
        return requests;
    }

    public Optional<FolderRequest> findById(String requestId) throws IOException {
        return list().stream().filter(request -> request.id().equals(requestId)).findFirst();
    }

    public List<FolderRequest> activeFor(String folderNumber) throws IOException {
        return list().stream()
                .filter(FolderRequest::active)
                .filter(request -> request.folderNumber().equalsIgnoreCase(folderNumber))
                .sorted(QUEUE_ORDER)
                .toList();
    }

    public FolderRequest create(Employee actor, String folderNumber, String requesterEmployeeId,
                                String priority, boolean reserveOnReturn, String department, String runner)
            throws IOException {
        synchronized (storage) {
            return createLocked(actor, folderNumber, requesterEmployeeId, priority, reserveOnReturn,
                    department, runner);
        }
    }

    private FolderRequest createLocked(Employee actor, String folderNumber, String requesterEmployeeId,
                                       String priority, boolean reserveOnReturn, String department, String runner)
            throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        if (!Roles.canCreateRequests(staff) || !Roles.isValid(staff.role())) {
            throw new SecurityException("Only active staff may request a folder.");
        }
        FolderRecord folder = folder(folderNumber);
        Employee requester = requesterEmployeeId == null || requesterEmployeeId.isBlank()
                ? staff : employeeReference(requesterEmployeeId)
                .orElseThrow(() -> new IllegalArgumentException("Requester employee was not found."));
        if (!requester.active()) {
            throw new IllegalArgumentException("The requester account is inactive.");
        }
        // Unknown/legacy roles fail closed at enqueue (as they do at checkout
        // via Roles.canCheckout): such a request could never be fulfilled and
        // would block the queue head. Verification is deliberately not
        // required here — an unverified clinician may queue and be verified
        // before fulfillment.
        if (!Roles.isValid(requester.role())) {
            throw new IllegalArgumentException("The requester account does not have a recognized role.");
        }
        if (!staff.id().equals(requester.id()) && !Roles.canCreateRequestsForOthers(staff)) {
            throw new SecurityException("Only reception or an administrator may create a request for someone else.");
        }
        // Identity is the employee ID only: two different employees who
        // share a display name must both be able to queue for the folder.
        boolean duplicate = list().stream()
                .filter(FolderRequest::active)
                .filter(request -> request.folderNumber().equalsIgnoreCase(folder.folderNumber()))
                .anyMatch(request -> request.requesterEmployeeId().equals(requester.id()));
        if (duplicate) {
            throw new IllegalArgumentException("An active request for this folder already exists for "
                    + requester.displayName() + ".");
        }

        String reason = "";
        RequestStatus status = RequestStatus.QUEUED;
        if (folder.archived()) {
            status = RequestStatus.UNAVAILABLE;
            reason = "Folder is archived";
        } else if (folder.status() == FolderStatus.MISSING) {
            status = RequestStatus.UNAVAILABLE;
            reason = "Folder is missing";
        }
        String ward = department == null || department.isBlank() ? requester.department() : department;
        ward = Validation.required(ward, "Ward / department");
        Instant now = clock.instant();
        FolderRequest request = new FolderRequest(UuidGenerator.generateV7().toString(), folder.folderNumber(),
                requester.id(), requester.displayName(), ward, RequestPriority.parse(priority), status,
                reserveOnReturn, Validation.optional(runner), reason, now, now, null, null);
        save(request);
        record("REQUEST_CREATED", folder, staff.username(), requester.displayName(), ward,
                request.runner(), CirculationService.location(folder), CirculationService.location(folder),
                "Request created with " + request.priority() + " priority");
        if (status == RequestStatus.UNAVAILABLE) {
            notifyQuietly(requester.id(), NotificationService.REQUEST_UNAVAILABLE, folder.folderNumber(),
                    "Request for " + folder.folderNumber() + " is unavailable: " + reason + ".");
        }
        refresh();
        return findById(request.id()).orElse(request);
    }

    /**
     * Reconciles queue state with folder state: promotes the first request for
     * an available folder, expires holds, and marks missing/archived folders
     * unavailable.
     */
    public int refresh() throws IOException {
        synchronized (storage) {
            return refreshLocked();
        }
    }

    private int refreshLocked() throws IOException {
        Instant now = clock.instant();
        ArrayList<FolderRequest> requests = new ArrayList<>(list());
        ArrayList<FolderRecord> folders = new ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
        boolean requestsChanged = false;
        boolean foldersChanged = false;
        // Notifications are only sent after both files persist, so a failed
        // write cannot announce transitions that never happened (and then
        // re-announce them on the next refresh).
        List<String[]> pendingNotifications = new ArrayList<>();
        Map<String, Employee> employeeById = new HashMap<>();
        for (Employee employee : storage.readList(Storage.EMPLOYEES, Employee.class)) {
            employeeById.put(employee.id(), employee);
        }

        // 1. Expire holds that passed their deadline.
        for (int i = 0; i < requests.size(); i++) {
            FolderRequest request = requests.get(i);
            if (request.status() == RequestStatus.RESERVED
                    && (request.reservedUntil() == null || !request.reservedUntil().isAfter(now))) {
                requests.set(i, request.withStatus(RequestStatus.EXPIRED, now, "Reservation hold expired"));
                requestsChanged = true;
                FolderRecord folder = findFolder(folders, request.folderNumber());
                if (folder != null && request.id().equals(folder.reservedForRequestId())) {
                    replaceFolder(folders, folder.clearReservation());
                    foldersChanged = true;
                }
                queueNotification(pendingNotifications, request.requesterEmployeeId(),
                        NotificationService.RESERVATION_EXPIRED,
                        request.folderNumber(), "The reservation for " + request.folderNumber()
                                + " expired and was released to the next request.");
            }
        }

        // 2. Mark requests whose folder cannot be fulfilled.
        for (int i = 0; i < requests.size(); i++) {
            FolderRequest request = requests.get(i);
            if (!request.active()) continue;
            FolderRecord folder = findFolder(folders, request.folderNumber());
            String reason = null;
            if (folder == null) reason = "Folder no longer exists";
            else if (folder.archived()) reason = "Folder is archived";
            else if (folder.status() == FolderStatus.MISSING) reason = "Folder is missing";
            if (reason == null) {
                Employee requester = employeeById.get(request.requesterEmployeeId());
                if (requester == null || !requester.active()) {
                    reason = "Requester account is unavailable";
                }
            }
            if (reason != null && request.status() != RequestStatus.UNAVAILABLE) {
                requests.set(i, request.withStatus(RequestStatus.UNAVAILABLE, now, reason));
                requestsChanged = true;
                if (folder != null && request.id().equals(folder.reservedForRequestId())) {
                    replaceFolder(folders, folder.clearReservation());
                    foldersChanged = true;
                }
                queueNotification(pendingNotifications, request.requesterEmployeeId(),
                        NotificationService.REQUEST_UNAVAILABLE,
                        request.folderNumber(), "Request for " + request.folderNumber()
                                + " is unavailable: " + reason + ".");
            }
        }

        // 3. Promote the next request for every available folder.
        LinkedHashSet<String> numbers = new LinkedHashSet<>();
        for (FolderRequest request : requests) {
            if (request.active()) numbers.add(request.folderNumber());
        }
        for (FolderRecord folder : folders) {
            if (!folder.reservedForRequestId().isBlank()) numbers.add(folder.folderNumber());
        }
        for (String number : numbers) {
            FolderRecord folder = findFolder(folders, number);
            if (folder == null || folder.archived() || folder.status() == FolderStatus.MISSING) continue;
            if (folder.status() == FolderStatus.BORROWED) {
                for (int i = 0; i < requests.size(); i++) {
                    FolderRequest request = requests.get(i);
                    if (request.folderNumber().equalsIgnoreCase(number) && request.active()
                            && request.status() == RequestStatus.READY) {
                        requests.set(i, request.withStatus(RequestStatus.QUEUED, now, "Folder is borrowed"));
                        requestsChanged = true;
                    }
                }
                if (!folder.reservedForRequestId().isBlank() && !folder.hasActiveReservation(now)) {
                    replaceFolder(folders, folder.clearReservation());
                    foldersChanged = true;
                }
                continue;
            }
            if (folder.status() != FolderStatus.ON_SHELF) continue;

            if (folder.hasActiveReservation(now)) {
                // Validate the holder against the in-memory requests: legacy
                // or partially persisted state can leave the folder pointing
                // at a request that is already terminal (or gone), which
                // steps 1-2 no longer touch. Clear such a dangling
                // reservation and fall through to promotion instead of
                // stalling the queue until reservedUntil passes.
                FolderRequest holder = null;
                for (FolderRequest request : requests) {
                    if (request.id().equals(folder.reservedForRequestId())) {
                        holder = request;
                        break;
                    }
                }
                if (holder == null || holder.status() != RequestStatus.RESERVED) {
                    FolderRecord cleared = folder.clearReservation();
                    replaceFolder(folders, cleared);
                    foldersChanged = true;
                    folder = cleared;
                } else {
                    for (int i = 0; i < requests.size(); i++) {
                        FolderRequest request = requests.get(i);
                        if (request.folderNumber().equalsIgnoreCase(number) && request.active()
                                && request.status() == RequestStatus.READY
                                && !request.id().equals(folder.reservedForRequestId())) {
                            requests.set(i, request.withStatus(RequestStatus.QUEUED, now, ""));
                            requestsChanged = true;
                        }
                    }
                    notifyExpiring(folder, requests, now, pendingNotifications);
                    continue;
                }
            }

            if (!folder.reservedForRequestId().isBlank()) {
                replaceFolder(folders, folder.clearReservation());
                foldersChanged = true;
            }
            List<FolderRequest> active = activeFor(requests, number);
            if (active.isEmpty()) continue;
            FolderRequest first = active.get(0);
            int firstIndex = indexOf(requests, first.id());
            if (first.reserveOnReturn()) {
                Instant until = first.reservedUntil();
                if (first.status() != RequestStatus.RESERVED || until == null) {
                    until = now.plus(policies.loadOrDefaults().reservationHoldHours(), ChronoUnit.HOURS);
                    requests.set(firstIndex, first.withReservedUntil(until, now));
                    requestsChanged = true;
                    queueNotification(pendingNotifications, first.requesterEmployeeId(),
                            NotificationService.RESERVATION_READY,
                            first.folderNumber(), first.folderNumber() + " is reserved for you until " + until + ".");
                }
                // Self-heal a partially persisted promotion: an already
                // RESERVED request whose folder reservation never reached
                // disk gets the folder side written now.
                if (!first.id().equals(folder.reservedForRequestId()) || !until.equals(folder.reservedUntil())) {
                    replaceFolder(folders, folder.withReservation(first.id(), until));
                    foldersChanged = true;
                }
            } else if (first.status() != RequestStatus.READY) {
                requests.set(firstIndex, first.withStatus(RequestStatus.READY, now, ""));
                requestsChanged = true;
                queueNotification(pendingNotifications, first.requesterEmployeeId(),
                        NotificationService.REQUEST_READY,
                        first.folderNumber(), first.folderNumber() + " is ready for pickup.");
            }
            for (int i = 0; i < requests.size(); i++) {
                FolderRequest request = requests.get(i);
                if (request.folderNumber().equalsIgnoreCase(number) && request.active()
                        && request.status() == RequestStatus.READY && !request.id().equals(first.id())) {
                    requests.set(i, request.withStatus(RequestStatus.QUEUED, now, ""));
                    requestsChanged = true;
                }
            }
        }

        if (requestsChanged) storage.writeList(Storage.REQUESTS, requests);
        if (foldersChanged) storage.writeList(Storage.FOLDERS, folders);
        for (String[] pending : pendingNotifications) {
            notifyQuietly(pending[0], pending[1], pending[2], pending[3]);
        }
        return (requestsChanged ? 1 : 0) + (foldersChanged ? 1 : 0);
    }

    /** Fulfills a request by checking the folder out to the requester. */
    public FolderRequest fulfill(Employee actor, String requestId, String runner) throws IOException {
        synchronized (storage) {
            return fulfillLocked(actor, requestId, runner);
        }
    }

    private FolderRequest fulfillLocked(Employee actor, String requestId, String runner) throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        // Reconcile first so an expired hold cannot be fulfilled from stale
        // state: refresh expires it and promotes the next request before we
        // read the request or check head-of-queue.
        refreshLocked();
        FolderRequest request = findById(Validation.required(requestId, "Request"))
                .orElseThrow(() -> new IllegalArgumentException("Request was not found."));
        if (!request.active() || request.status() == RequestStatus.UNAVAILABLE) {
            throw new IllegalArgumentException("Only queued, ready, or reserved requests can be fulfilled.");
        }
        Employee requester = employeeById(request.requesterEmployeeId())
                .orElseThrow(() -> new IllegalArgumentException("Requester employee was not found."));
        if (!requester.active()) throw new IllegalArgumentException("The requester account is inactive.");
        if (!Roles.canCheckout(requester)) {
            throw new SecurityException("The requester is not eligible to check out folders.");
        }
        if (!staff.id().equals(requester.id()) && !Roles.canWorkQueue(staff)) {
            throw new SecurityException("Only the requester or a queue worker may fulfill this request.");
        }
        FolderRecord folder = folder(request.folderNumber());
        if (folder.archived()) throw new IllegalArgumentException("An archived folder cannot be fulfilled.");
        if (folder.status() != FolderStatus.ON_SHELF) {
            throw new IllegalArgumentException("Folder is " + folder.status().name().toLowerCase()
                    + " and cannot be fulfilled yet.");
        }
        Instant now = clock.instant();
        if (folder.hasActiveReservation(now) && !folder.reservedForRequestId().equals(request.id())) {
            throw new SecurityException("Folder " + folder.folderNumber() + " is reserved for another request.");
        }
        boolean reservationHolder = folder.hasActiveReservation(now)
                && folder.reservedForRequestId().equals(request.id());
        if (!reservationHolder) {
            java.util.List<FolderRequest> active = activeFor(folder.folderNumber());
            if (!active.isEmpty() && !active.get(0).id().equals(request.id())) {
                throw new SecurityException("Another request is ahead of this one in the queue for "
                        + folder.folderNumber() + ".");
            }
        }
        String nextRunner = runner == null || runner.isBlank() ? request.runner() : Validation.optional(runner);
        LocalDate due = LocalDate.now(clock).plusDays(policies.loadOrDefaults().loanDays());
        FolderRecord checkedOut = folder.clearMissingLifecycle().clearReservation().withState(
                folder.archived(), folder.archiveBox(), FolderStatus.BORROWED, requester.displayName(),
                request.department(), nextRunner, due, LocalDate.now(clock));
        archive.save(checkedOut);
        FolderRequest fulfilled = request.withFulfilled(nextRunner, now);
        save(fulfilled);
        record("CHECKOUT", checkedOut, staff.username(), requester.displayName(), request.department(),
                nextRunner, CirculationService.location(folder), CirculationService.location(checkedOut),
                "Fulfilled request " + request.id());
        appendAuditQuietly(Map.of(
                "id", fulfilled.id(),
                "action", "REQUEST_FULFILLED",
                "folderNumber", fulfilled.folderNumber(),
                "actor", staff.username(),
                "timestamp", now.toString()));
        notifyQuietly(requester.id(), NotificationService.REQUEST_FULFILLED, request.folderNumber(),
                "Your request for " + request.folderNumber() + " was fulfilled.");
        refresh();
        return fulfilled;
    }

    public FolderRequest cancel(Employee actor, String requestId, String reason) throws IOException {
        synchronized (storage) {
            return cancelLocked(actor, requestId, reason);
        }
    }

    private FolderRequest cancelLocked(Employee actor, String requestId, String reason) throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        FolderRequest request = findById(Validation.required(requestId, "Request"))
                .orElseThrow(() -> new IllegalArgumentException("Request was not found."));
        if (!request.active()) throw new IllegalArgumentException("This request is already closed.");
        if (!staff.id().equals(request.requesterEmployeeId()) && !Roles.canWorkQueue(staff)) {
            throw new SecurityException("Only the requester or a queue worker may cancel this request.");
        }
        Instant now = clock.instant();
        String note = reason == null || reason.isBlank() ? "Cancelled" : reason;
        FolderRequest cancelled = request.withStatus(RequestStatus.CANCELLED, now, note);
        save(cancelled);
        FolderRecord folder = findFolder(request.folderNumber());
        if (folder != null && request.id().equals(folder.reservedForRequestId())) {
            archive.save(folder.clearReservation());
        }
        appendAuditQuietly(Map.of(
                "id", cancelled.id(),
                "action", "REQUEST_CANCELLED",
                "folderNumber", cancelled.folderNumber(),
                "actor", staff.username(),
                "reason", note,
                "timestamp", now.toString()));
        if (!staff.id().equals(request.requesterEmployeeId())) {
            notifyQuietly(request.requesterEmployeeId(), NotificationService.REQUEST_CANCELLED,
                    request.folderNumber(), "Your request for " + request.folderNumber() + " was cancelled: " + note + ".");
        }
        refresh();
        return cancelled;
    }

    /** Records/Admin releases a hold early with a required reason. */
    public FolderRequest release(Employee actor, String requestId, String reason) throws IOException {
        synchronized (storage) {
            return releaseLocked(actor, requestId, reason);
        }
    }

    private FolderRequest releaseLocked(Employee actor, String requestId, String reason) throws IOException {
        Employee staff = authorization.requireActive(actor == null ? null : actor.username());
        if (!Roles.canReleaseHold(staff)) {
            throw new SecurityException("Only Records or an administrator may release a reservation hold.");
        }
        String note = Validation.required(reason, "Release reason");
        FolderRequest request = findById(Validation.required(requestId, "Request"))
                .orElseThrow(() -> new IllegalArgumentException("Request was not found."));
        if (request.status() != RequestStatus.RESERVED) {
            throw new IllegalArgumentException("Only a reserved hold can be released.");
        }
        Instant now = clock.instant();
        FolderRequest released = request.withStatus(RequestStatus.EXPIRED, now, "Hold released: " + note);
        save(released);
        FolderRecord folder = findFolder(request.folderNumber());
        if (folder != null && request.id().equals(folder.reservedForRequestId())) {
            archive.save(folder.clearReservation());
        }
        appendAuditQuietly(Map.of(
                "id", released.id(),
                "action", "HOLD_OVERRIDE",
                "folderNumber", released.folderNumber(),
                "actor", staff.username(),
                "reason", note,
                "timestamp", now.toString()));
        notifyQuietly(request.requesterEmployeeId(), NotificationService.HOLD_RELEASED,
                request.folderNumber(), "Your hold on " + request.folderNumber()
                        + " was released: " + note + ".");
        refresh();
        return released;
    }

    @Override
    public FolderRecord beforeCheckout(FolderRecord folder, String borrower, String actorUsername)
            throws IOException {
        Instant now = clock.instant();
        if (!folder.hasActiveReservation(now)) return folder;
        FolderRequest reserved = findById(folder.reservedForRequestId()).orElse(null);
        if (reserved == null) {
            // A dangling reservation must fail closed, not become checkoutable by anyone.
            throw new SecurityException("Folder " + folder.folderNumber() + " is reserved for another request"
                    + " until " + folder.reservedUntil() + ".");
        }
        if (!matchesBorrower(reserved, borrower)) {
            throw new SecurityException("Folder " + folder.folderNumber() + " is reserved for "
                    + reserved.requesterName() + " until " + folder.reservedUntil() + ".");
        }
        return folder;
    }

    @Override
    public void afterCheckout(FolderRecord folder, String borrower) throws IOException {
        synchronized (storage) {
            afterCheckoutLocked(folder, borrower);
        }
    }

    private void afterCheckoutLocked(FolderRecord folder, String borrower) throws IOException {
        ArrayList<FolderRequest> requests = new ArrayList<>(list());
        Instant now = clock.instant();
        // One physical loan fulfills at most one request: the first matching
        // request in queue order.
        for (FolderRequest candidate : activeFor(requests, folder.folderNumber())) {
            if (matchesBorrower(candidate, borrower)
                    || candidate.id().equals(folder.reservedForRequestId())) {
                int index = indexOf(requests, candidate.id());
                requests.set(index, candidate.withFulfilled(folder.runner(), now));
                storage.writeList(Storage.REQUESTS, requests);
                appendAuditQuietly(Map.of(
                        "id", candidate.id(),
                        "action", "REQUEST_FULFILLED",
                        "folderNumber", candidate.folderNumber(),
                        "actor", Validation.optional(borrower),
                        "timestamp", now.toString()));
                break;
            }
        }
        refresh();
    }

    @Override
    public void afterReturn(FolderRecord folder) throws IOException {
        refresh();
    }

    /** True when the folder currently has a live reservation for another holder. */
    public boolean reservedForOther(FolderRecord folder, String borrower) throws IOException {
        Instant now = clock.instant();
        if (!folder.hasActiveReservation(now)) return false;
        FolderRequest reserved = findById(folder.reservedForRequestId()).orElse(null);
        return reserved == null || !matchesBorrower(reserved, borrower);
    }

    private static void queueNotification(List<String[]> pending, String recipientId, String type,
                                          String folderNumber, String message) {
        pending.add(new String[]{recipientId, type, folderNumber, message});
    }

    private void notifyExpiring(FolderRecord folder, List<FolderRequest> requests, Instant now,
                                List<String[]> pendingNotifications)
            throws IOException {
        if (folder.reservedUntil() == null) return;
        long minutes = ChronoUnit.MINUTES.between(now, folder.reservedUntil());
        if (minutes < 0 || minutes > 120) return;
        FolderRequest reserved = null;
        for (FolderRequest request : requests) {
            if (request.id().equals(folder.reservedForRequestId())) {
                reserved = request;
                break;
            }
        }
        if (reserved == null || reserved.status() != RequestStatus.RESERVED) return;
        if (notifications.sentToday(folder.folderNumber(), NotificationService.RESERVATION_EXPIRING,
                reserved.requesterEmployeeId())) {
            return;
        }
        queueNotification(pendingNotifications, reserved.requesterEmployeeId(),
                NotificationService.RESERVATION_EXPIRING,
                folder.folderNumber(), "Your hold on " + folder.folderNumber()
                        + " expires at " + folder.reservedUntil() + ".");
    }

    private List<FolderRequest> activeFor(List<FolderRequest> requests, String folderNumber) {
        return requests.stream()
                .filter(FolderRequest::active)
                .filter(request -> request.folderNumber().equalsIgnoreCase(folderNumber))
                .sorted(QUEUE_ORDER)
                .toList();
    }

    private boolean matchesBorrower(FolderRequest request, String borrower) throws IOException {
        String value = borrower == null ? "" : borrower.trim();
        if (value.isEmpty()) {
            return false;
        }
        // When the borrower text resolves to a known account, identity is
        // that account: a display name typed for the holder by somebody
        // else resolves to the other account and does not match.
        Employee borrowerAccount = AuthorizationService.resolveEmployee(
                storage.readList(Storage.EMPLOYEES, Employee.class), value).orElse(null);
        if (borrowerAccount != null) {
            return borrowerAccount.id().equals(request.requesterEmployeeId());
        }
        if (value.equalsIgnoreCase(request.requesterName())
                || value.equalsIgnoreCase(request.requesterEmployeeId())) {
            return true;
        }
        // Borrower may also be typed as the requester's username (the form
        // itself asks for "Requester username"), not only display name/ID.
        return employeeById(request.requesterEmployeeId())
                .map(Employee::username)
                .filter(username -> username.equalsIgnoreCase(value))
                .isPresent();
    }

    private FolderRecord folder(String folderNumber) throws IOException {
        return archive.findByNumber(Validation.required(folderNumber, "Folder number"))
                .orElseThrow(() -> new IllegalArgumentException("No folder with number " + folderNumber + "."));
    }

    private Optional<Employee> employeeById(String employeeId) throws IOException {
        String id = employeeId == null ? "" : employeeId.trim();
        if (id.isEmpty()) return Optional.empty();
        return storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .filter(employee -> employee.id().equals(id))
                .findFirst();
    }

    /** Requests may name the requester by employee ID or by username. */
    private Optional<Employee> employeeReference(String reference) throws IOException {
        String value = reference == null ? "" : reference.trim();
        if (value.isEmpty()) return Optional.empty();
        return storage.readList(Storage.EMPLOYEES, Employee.class).stream()
                .filter(employee -> employee.id().equals(value)
                        || employee.username().equalsIgnoreCase(value))
                .findFirst();
    }

    private void save(FolderRequest request) throws IOException {
        synchronized (storage) {
            saveLocked(request);
        }
    }

    private void saveLocked(FolderRequest request) throws IOException {
        List<FolderRequest> requests = new ArrayList<>(list());
        boolean replaced = false;
        for (int i = 0; i < requests.size(); i++) {
            if (requests.get(i).id().equals(request.id())) {
                requests.set(i, request);
                replaced = true;
                break;
            }
        }
        if (!replaced) requests.add(request);
        storage.writeList(Storage.REQUESTS, requests);
    }

    private static FolderRecord findFolder(List<FolderRecord> folders, String folderNumber) {
        return folders.stream()
                .filter(folder -> folder.folderNumber().equalsIgnoreCase(folderNumber))
                .findFirst().orElse(null);
    }

    private static void replaceFolder(List<FolderRecord> folders, FolderRecord updated) {
        for (int i = 0; i < folders.size(); i++) {
            if (folders.get(i).id().equals(updated.id())) {
                folders.set(i, updated);
                return;
            }
        }
    }

    private FolderRecord findFolder(String folderNumber) throws IOException {
        return archive.findByNumber(folderNumber).orElse(null);
    }

    private static int indexOf(List<FolderRequest> requests, String requestId) {
        for (int i = 0; i < requests.size(); i++) {
            if (requests.get(i).id().equals(requestId)) return i;
        }
        return -1;
    }

    private void notifyQuietly(String recipientEmployeeId, String type, String folderNumber, String message) {
        if (recipientEmployeeId == null || recipientEmployeeId.isBlank()) return;
        try {
            notifications.send(recipientEmployeeId, type, folderNumber, message);
        } catch (IOException failure) {
            // Notifications are best-effort and must not undo a queue action,
            // but the failure must not vanish silently either.
            Logs.error("Failed to send " + type + " notification to " + recipientEmployeeId, failure);
        }
    }

    /**
     * Audit appends must never fail a completed mutation (the record is
     * already persisted): log the loss and continue, mirroring
     * PolicyService's auditQuietly pattern.
     */
    private void appendAuditQuietly(java.util.Map<String, String> event) {
        try {
            storage.appendEvent(event);
        } catch (IOException | RuntimeException failure) {
            Logs.error("Failed to append audit event " + event.get("action"), failure);
        }
    }

    private LogEntry record(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws IOException {
        synchronized (storage) {
            return recordLocked(action, folder, actor, borrower, department, runner, from, to, note);
        }
    }

    private LogEntry recordLocked(String action, FolderRecord folder, String actor, String borrower,
                               String department, String runner, String from, String to, String note)
            throws IOException {
        LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), action,
                folder.folderNumber(), Validation.optional(actor), Validation.optional(borrower),
                Validation.optional(department), Validation.optional(runner), from, to, clock.instant(), note);
        List<LogEntry> logEntries = new ArrayList<>(storage.readList(Storage.LOGS, LogEntry.class));
        logEntries.add(logEntry);
        storage.writeList(Storage.LOGS, logEntries);
        appendAuditQuietly(Map.of(
                "id", logEntry.id(),
                "action", logEntry.action(),
                "folderNumber", logEntry.folderNumber(),
                "actor", logEntry.actor(),
                "timestamp", logEntry.timestamp().toString(),
                "note", logEntry.note()));
        return logEntry;
    }
}
