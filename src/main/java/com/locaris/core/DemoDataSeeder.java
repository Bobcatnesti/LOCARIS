package com.locaris.core;

import com.locaris.Config;
import com.locaris.identity.Roles;
import com.locaris.modules.LocarisApplication;
import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.RequestPriority;
import com.locaris.models.RequestStatus;
import com.locaris.models.Notification;
import com.locaris.models.Patient;
import com.locaris.models.LogEntry;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.PasswordService;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.EmployeeService;
import com.locaris.services.MissingService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.ShelfService;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Creates a clearly fictional demo dataset whose relative overdue/archived
 * states are computed from the run date.
 *
 * <p>Target: 78 employee accounts, 12 shelves, and 100 demo folders (each
 * with its own fictional patient), plus seeded folder requests so the queue
 * has content on first launch. The primary demo logins are
 * {@code admin/admin123}, {@code doctor/doctor123},
 * {@code reception/reception123}, {@code records/records123},
 * {@code clerk/clerk123}, and {@code nurse/nurse123}. The seeder is
 * idempotent: rerunning it fills
 * only missing demo records and never counts or mutates non-demo records
 * (including demo folders a user has since returned or restored).</p>
 */
public final class DemoDataSeeder {
    private static final int TARGET_FOLDERS = 100;

    /** Demo shelves with intentionally varied thresholds so every capacity class is represented. */
    private record ShelfSpec(String code, int crampedAt, int fullAt) {
    }

    private static final List<ShelfSpec> SHELF_SPECS = List.of(
            new ShelfSpec("DEMO-A", 4, 7), new ShelfSpec("DEMO-B", 4, 7),
            new ShelfSpec("DEMO-C", 6, 9), new ShelfSpec("DEMO-D", 6, 9),
            new ShelfSpec("DEMO-E", 8, 12), new ShelfSpec("DEMO-F", 8, 12),
            new ShelfSpec("DEMO-G", 3, 5), new ShelfSpec("DEMO-H", 3, 5),
            new ShelfSpec("DEMO-I", 10, 15), new ShelfSpec("DEMO-J", 10, 15),
            new ShelfSpec("DEMO-K", 5, 8), new ShelfSpec("DEMO-L", 5, 8));
    private static final List<String> WARDS = List.of("Ward A", "Ward B", "Ward C", "Ward D");
    private static final String RECOVERY = "recover123";

    private DemoDataSeeder() {
    }

    public static void main(String[] args) throws Exception {
        seed(new Config().dataDirectory());
    }

    /**
     * Seeds the demo dataset into any data directory under the same
     * single-instance lock the application uses, so the standalone
     * {@code main} can never seed underneath a running instance.
     */
    public static void seed(Path dataDirectory) throws Exception {
        Files.createDirectories(dataDirectory);
        try (LocarisApplication.InstanceLock lock =
                     LocarisApplication.acquireSingleInstanceLock(dataDirectory)) {
            seedLocked(dataDirectory);
        }
    }

    /** Seeds assuming the caller already holds the data directory's instance lock. */
    public static void seedLocked(Path dataDirectory) throws Exception {
        Storage storage = new Storage(dataDirectory);
        // Seeding performs hundreds of whole-file writes; deferring fsync
        // for the duration keeps them fast on any disk while atomic moves
        // still protect against torn files. The dataset is regenerable.
        storage.beginBulkLoad();
        try {
        storage.initialize();

        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        Employee bootstrap = employees.list().stream()
                .filter(employee -> Roles.isAdmin(employee) && employee.active())
                .findFirst()
                .orElse(null);
        if (bootstrap == null || !Roles.canManageFolders(bootstrap)) {
            throw new IllegalStateException("Demo seeding requires an active administrator account; "
                    + "reactivate one or choose another data directory.");
        }
        admin = bootstrap;
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                Clock.systemDefaultZone());

        ensureAccountsParallel(storage, employees, admin);

        for (ShelfSpec spec : SHELF_SPECS) {
            if (shelves.findByCode(spec.code()).isEmpty()) {
                shelves.create(spec.code(), spec.crampedAt(), spec.fullAt(), admin.username());
            }
        }

        List<Employee> doctors = employees.list().stream().filter(employee -> Roles.isDoctor(employee)
                && Roles.canCheckout(employee)).toList();
        List<Employee> nurses = employees.list().stream().filter(employee -> Roles.isNurse(employee)
                && employee.active()).toList();

        int added;
        synchronized (storage) {
            added = seedFolders(storage, admin, doctors, nurses);
        }
        missing.applyLifecycle();
        synchronized (storage) {
            seedClaims(storage, admin, policies.loadOrDefaults().claimValidityDays(), doctors);
        }
        synchronized (storage) {
            seedRequests(storage, policies);
        }

        System.out.printf("Demo data ready: %d employees, %d shelves, %d patients, %d folders (%d added).%n",
                employees.list().size(), shelves.list().size(), patients.list().size(),
                archive.list().size(), added);
        System.out.println("Sign in with:");
        System.out.println("  admin     / admin123");
        System.out.println("  doctor    / doctor123");
        System.out.println("  reception / reception123");
        System.out.println("  records   / records123");
        System.out.println("  clerk     / clerk123");
        System.out.println("  nurse     / nurse123");
        System.out.println("All demo accounts use recovery code: " + RECOVERY);
        } finally {
            storage.endBulkLoad();
        }
    }

    /**
     * Ensures every demo account, hashing passwords in parallel. Account
     * creation hashes PBKDF2 outside the storage lock (see
     * {@code EmployeeService.create}), so the work scales with the cores
     * the JVM reports — 1 on a single-core box (fully sequential, template
     * order preserved), 2 on a default GitHub Codespace, up to a bounded
     * 8 on large machines where more threads than cores cannot help.
     * Usernames and hospital IDs are distinct across templates, and the
     * storage-locked insert makes duplicate races impossible regardless.
     */
    private static void ensureAccountsParallel(Storage storage, EmployeeService employees, Employee admin)
            throws Exception {
        List<DemoAccount> primaryAccounts = List.of(
                new DemoAccount("doctor", "Dr. Demo", Roles.DOCTOR, "DEMO-H-0002", "Ward A",
                        "Mon-Fri 08:00-17:00", "doctor123"),
                new DemoAccount("reception", "Demo Reception", Roles.RECEPTIONIST, "DEMO-H-0003",
                        "Reception", "", "reception123"),
                new DemoAccount("records", "Demo Records Officer", Roles.RECORDS_OFFICER, "DEMO-H-0004",
                        "Records", "", "records123"),
                new DemoAccount("clerk", "Demo Clerk", Roles.CLERK, "DEMO-H-0021",
                        "Records", "", "clerk123"),
                new DemoAccount("nurse", "Demo Nurse", Roles.NURSE, "DEMO-H-0022",
                        "Ward A", "", "nurse123"));

        int parallelism = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        if (parallelism == 1) {
            for (DemoAccount account : primaryAccounts) {
                ensureAccount(employees, admin, account);
            }
        } else {
        ExecutorService pool = Executors.newFixedThreadPool(parallelism, runnable -> {
            Thread thread = new Thread(runnable, "demo-account-seeder");
            thread.setDaemon(true);
            return thread;
        });
        List<Future<?>> futures = new ArrayList<>();
        boolean failed = false;
        try {
            for (DemoAccount account : primaryAccounts) {
                futures.add(pool.submit(() -> {
                    ensureAccount(employees, admin, account);
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof Exception exception) {
                        throw exception;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw e;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failed = true;
            throw e;
        } catch (Exception | Error e) {
            failed = true;
            throw e;
        } finally {
            if (failed) {
                // Stop and drain workers before unwinding: orphaned tasks
                // would otherwise keep writing employees.json through this
                // Storage instance after the caller released the lock.
                futures.forEach(future -> future.cancel(true));
                pool.shutdownNow();
                // Tasks are finite (queued ones cancelled; running ones are
                // bounded CPU hashing plus a locked write), so drain until
                // the workers are really done instead of giving up after a
                // fixed wait and releasing the instance lock under them.
                boolean terminated = false;
                while (!terminated) {
                    try {
                        terminated = pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } else {
                pool.shutdown();
            }
        }
        }
        ensureFillerAccountsBatch(storage, employees, admin);
        reorderEmployeesByUsername(storage, employees);
    }

    /**
     * Rewrites employees.json in stable username order. Parallel inserts
     * land in completion order, and borrower/claimant rotation walks the
     * employee list, so a canonical order keeps fresh seeds identical on
     * every machine (and identical to the sequential path).
     */
    private static void reorderEmployeesByUsername(Storage storage, EmployeeService employees)
            throws Exception {
        List<Employee> ordered = new ArrayList<>(employees.list());
        ordered.sort(java.util.Comparator.comparing(Employee::username));
        if (!ordered.equals(employees.list())) {
            storage.writeList(Storage.EMPLOYEES, ordered);
        }
    }

    /**
     * Inserts every missing filler account (templates + generated roster)
     * with one employees.json write. All filler accounts share the two
     * published demo credentials, so their PBKDF2 hashes are computed once
     * per distinct password instead of twice per account (78 accounts
     * would otherwise mean ~150 sequential hashes). Real accounts created
     * through the app still always get unique salts via EmployeeService.
     */
    private static void ensureFillerAccountsBatch(Storage storage, EmployeeService employees, Employee admin)
            throws Exception {
        List<Employee> existing = new ArrayList<>(employees.list());
        java.util.Set<String> usernames = new java.util.HashSet<>();
        java.util.Set<String> hospitalIds = new java.util.HashSet<>();
        for (Employee employee : existing) {
            usernames.add(employee.username().toLowerCase(Locale.ROOT));
            hospitalIds.add(employee.hospitalId().toUpperCase(Locale.ROOT));
        }
        PasswordService passwords = new PasswordService();
        Map<String, String> passwordHashByPassword = new HashMap<>();
        String sharedRecoveryHash = null;
        Instant now = Instant.now();
        List<Map<String, String>> events = new ArrayList<>();
        boolean addedAny = false;
        for (DemoAccount account : accountTemplates()) {
            String username = account.username().toLowerCase(Locale.ROOT);
            if (usernames.contains(username)) {
                continue;
            }
            String hospitalId = account.hospitalId().toUpperCase(Locale.ROOT);
            if (hospitalIds.contains(hospitalId)) {
                throw new IllegalArgumentException("Hospital ID " + hospitalId + " is already assigned.");
            }
            usernames.add(username);
            hospitalIds.add(hospitalId);
            String passwordHash = passwordHashByPassword.computeIfAbsent(account.password(), passwords::hash);
            if (sharedRecoveryHash == null) {
                sharedRecoveryHash = passwords.hash(RECOVERY);
            }
            Employee employee = new Employee(UuidGenerator.generateV7().toString(), username,
                    account.displayName(), account.role(), hospitalId, account.department(), account.schedule(),
                    true, admin.username(), now, passwordHash, sharedRecoveryHash, now, true);
            existing.add(employee);
            addedAny = true;
            events.add(Map.of("action", "EMPLOYEE_CREATED", "actor", admin.username(),
                    "employee", username, "hospitalId", hospitalId, "role", account.role(),
                    "at", now.toString()));
        }
        if (addedAny) {
            storage.writeList(Storage.EMPLOYEES, existing);
            storage.appendEvents(events);
        }
    }

    private static void ensureAccount(EmployeeService employees, Employee admin, DemoAccount account)
            throws Exception {
        ensureAccount(employees, admin, account.username(), account.displayName(), account.role(),
                account.hospitalId(), account.department(), account.schedule(), account.password());
    }

    private static void ensureAccount(EmployeeService employees, Employee admin, String username,
                                      String displayName, String role, String hospitalId, String department,
                                      String schedule, String password) throws Exception {
        if (employees.findByUsername(username).isPresent()) return;
        employees.create(admin, username, displayName, role, hospitalId, department, schedule,
                password, RECOVERY);
    }

    /**
     * Builds missing demo patients/folders (and their archive/checkout
     * pattern states) in memory and writes each file once. The previous
     * service-per-record version rewrote the whole folders/patients/
     * logs files hundreds of times; the resulting records are the
     * same, including the audit and log events.
     */
    private static int seedFolders(Storage storage, Employee admin, List<Employee> doctors,
                                   List<Employee> nurses) throws Exception {
        int added = 0;
        LocalDate today = LocalDate.now();
        List<Patient> patientList = new ArrayList<>(storage.readList(Storage.PATIENTS, Patient.class));
        Map<String, Patient> patientByNumber = new HashMap<>();
        for (Patient patient : patientList) {
            patientByNumber.putIfAbsent(patient.patientNumber().toUpperCase(Locale.ROOT), patient);
        }
        List<FolderRecord> folders = new ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
        Map<String, Integer> folderPosition = new HashMap<>();
        // Only demo folders count toward the demo target: pointing demo mode
        // at a populated directory must neither skip the dataset nor mutate
        // real records while claiming them for demo doctors.
        Map<String, FolderRecord> demoFolders = new HashMap<>();
        for (int i = 0; i < folders.size(); i++) {
            FolderRecord existing = folders.get(i);
            folderPosition.put(existing.folderNumber().toUpperCase(Locale.ROOT), i);
            String upperNumber = existing.folderNumber().toUpperCase(Locale.ROOT);
            if (upperNumber.startsWith("DEMO-F-")) {
                demoFolders.put(upperNumber, existing);
            }
        }
        List<LogEntry> logEntries = new ArrayList<>(storage.readList(Storage.LOGS, LogEntry.class));
        int initialLogEntries = logEntries.size();
        List<Map<String, String>> events = new ArrayList<>();
        boolean patientsDirty = false;
        boolean foldersDirty = false;

        for (int index = 1; demoFolders.size() < TARGET_FOLDERS && index <= TARGET_FOLDERS * 2; index++) {
            String patientNumber = String.format("DEMO-P-%04d", index);
            String folderNumber = String.format("DEMO-F-%04d", 1000 + index);

            String ward = WARDS.get((index - 1) % WARDS.size());
            String borrower = doctors.isEmpty() ? "Dr. Demo" : doctors.get(index % doctors.size()).displayName();
            String runner = nurses.isEmpty() ? "" : nurses.get(index % nurses.size()).displayName();

            FolderRecord existing = demoFolders.get(folderNumber);
            if (existing != null) {
                // Already on disk: never re-apply the seed pattern. New
                // folders reach disk only after applySeedPattern in the
                // single batched write below, so an interrupted seed leaves
                // them absent (recreated next run), never half-applied
                // on-shelf. An on-shelf demo folder found here was put back
                // deliberately (returned/restored), and reseeding must not
                // silently undo that or append a fresh CHECKOUT/ARCHIVE.
                continue;
            }

            Patient patient = patientByNumber.get(patientNumber);
            if (patient == null) {
                patient = new Patient(UuidGenerator.generateV7().toString(), patientNumber,
                        "Demo Patient " + String.format("%03d", index),
                        LocalDate.of(1950 + (index % 50), 1 + (index % 12), 1 + (index % 27)),
                        "", "FICTIONAL DEMO DATA — not a real patient.", Instant.now());
                patientList.add(patient);
                patientByNumber.put(patientNumber, patient);
                patientsDirty = true;
                events.add(Map.of("action", "PATIENT_CREATED", "actor", admin.username(),
                        "patientNumber", patientNumber, "timestamp", Instant.now().toString()));
            }

            String shelfCode = SHELF_SPECS.get((index - 1) % SHELF_SPECS.size()).code();
            FolderRecord folder = new FolderRecord(UuidGenerator.generateV7().toString(), patient.id(),
                    folderNumber, shelfCode, false, "", FolderStatus.ON_SHELF, "", "", "", null, today,
                    Instant.now(), null, "", "", null, null, "", null, "");
            folders.add(folder);
            folderPosition.put(folderNumber, folders.size() - 1);
            demoFolders.put(folderNumber, folder);
            added++;
            foldersDirty = true;
            events.add(Map.of("action", "FOLDER_CREATED", "actor", admin.username(),
                    "folderNumber", folderNumber, "timestamp", Instant.now().toString()));

            FolderRecord updated = applySeedPattern(index, folder, borrower, ward, runner,
                    admin, today, logEntries, events);
            if (updated != folder) {
                folders.set(folders.size() - 1, updated);
                demoFolders.put(folderNumber, updated);
            }
        }

        if (patientsDirty) {
            storage.writeList(Storage.PATIENTS, patientList);
        }
        if (foldersDirty) {
            storage.writeList(Storage.FOLDERS, folders);
        }
        if (logEntries.size() > initialLogEntries) {
            storage.writeList(Storage.LOGS, logEntries);
        }
        storage.appendEvents(events);
        return added;
    }

    /**
     * Applies the per-index demo state in memory (every 13th folder
     * archived, others loaned overdue) and records the same log
     * entries and audit events the service calls used to write.
     * Returns the folder unchanged when its index has no pattern.
     */
    private static FolderRecord applySeedPattern(int index, FolderRecord folder, String borrower, String ward,
                                                 String runner, Employee admin, LocalDate today,
                                                 List<LogEntry> logEntries,
                                                 List<Map<String, String>> events) {
        if (index % 13 == 0) {
            if (folder.hasActiveReservation(Instant.now())) {
                return folder;
            }
            FolderRecord archived = folder.withState(true, "ARC-01", folder.status(), folder.borrower(),
                    folder.department(), folder.runner(), folder.dueDate(), today);
            LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), "ARCHIVE",
                    folder.folderNumber(), admin.username(), "", "", "",
                    CirculationService.location(folder), CirculationService.location(archived),
                    Instant.now(), "Moved to long-term storage");
            logEntries.add(logEntry);
            events.add(Map.of("action", "FOLDER_ARCHIVED", "actor", admin.username(),
                    "folderNumber", folder.folderNumber(), "timestamp", logEntry.timestamp().toString()));
            events.add(Map.of("id", logEntry.id(), "action", "ARCHIVE",
                    "folderNumber", folder.folderNumber(), "actor", admin.username(),
                    "timestamp", logEntry.timestamp().toString(), "note", logEntry.note()));
            return archived;
        }
        LocalDate due = index % 11 == 0 ? today.minusDays(9)
                : index % 7 == 0 ? today.minusDays(4)
                : index % 5 == 0 ? today.minusDays(2)
                : null;
        if (due == null) {
            return folder;
        }
        FolderRecord borrowed = folder.clearMissingLifecycle().clearReservation()
                .withState(folder.archived(), folder.archiveBox(), FolderStatus.BORROWED, borrower, ward,
                        runner, due, today);
        LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), "CHECKOUT",
                folder.folderNumber(), admin.username(), borrower, ward, runner,
                CirculationService.location(folder), "borrowed", Instant.now(),
                "Checked out until " + due);
        logEntries.add(logEntry);
        events.add(Map.of("id", logEntry.id(), "action", "CHECKOUT",
                "folderNumber", folder.folderNumber(), "actor", admin.username(),
                "timestamp", logEntry.timestamp().toString(), "note", logEntry.note()));
        return borrowed;
    }

    /**
     * Seeds a realistic request queue in memory: roughly every 16th demo
     * folder gets one request, rotating requesters/priorities, with the
     * status {@code RequestService.refresh()} would leave it in (READY or
     * RESERVED with the folder hold written, QUEUED while borrowed,
     * UNAVAILABLE for missing/archived folders). Skipped entirely when any
     * demo-folder request already exists, so restarts stay idempotent.
     */
    private static void seedRequests(Storage storage, PolicyService policies) throws Exception {
        List<FolderRequest> requests = new ArrayList<>(storage.readList(Storage.REQUESTS, FolderRequest.class));
        for (FolderRequest existing : requests) {
            if (existing.folderNumber().toUpperCase(Locale.ROOT).startsWith("DEMO-F-")) {
                return;
            }
        }
        List<Employee> employees = storage.readList(Storage.EMPLOYEES, Employee.class);
        if (employees.isEmpty()) {
            return;
        }
        List<Employee> nurses = employees.stream().filter(employee -> Roles.isNurse(employee)
                && employee.active()).toList();
        List<FolderRecord> folders = new ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
        List<LogEntry> logEntries = new ArrayList<>(
                storage.readList(Storage.LOGS, LogEntry.class));
        List<Notification> notifications = new ArrayList<>(
                storage.readList(Storage.NOTIFICATIONS, Notification.class));
        int initialLogEntries = logEntries.size();
        List<Map<String, String>> events = new ArrayList<>();
        boolean foldersDirty = false;

        Instant now = Instant.now();
        Instant holdUntil = now.plus(policies.loadOrDefaults().reservationHoldHours(), ChronoUnit.HOURS);
        List<RequestPriority> priorities = List.of(RequestPriority.EMERGENCY, RequestPriority.URGENT,
                RequestPriority.ROUTINE);
        int eligibleSeen = 0;
        int seeded = 0;
        for (int i = 0; i < folders.size(); i++) {
            FolderRecord folder = folders.get(i);
            if (!folder.folderNumber().toUpperCase(Locale.ROOT).startsWith("DEMO-F-")
                    || folder.hasActiveReservation(now)) {
                continue;
            }
            if (eligibleSeen++ % 16 != 15) {
                continue;
            }
            int k = seeded++;
            Employee requester = employees.get(k % employees.size());
            String ward = requester.department().isBlank() ? "Ward A" : requester.department();
            String runner = k % 2 == 0 && !nurses.isEmpty()
                    ? nurses.get(k % nurses.size()).displayName() : "";
            RequestPriority priority = priorities.get(k % priorities.size());
            boolean reserve = k % 2 == 0;
            Instant createdAt = now.minus(java.time.Duration.ofMinutes(k));

            RequestStatus status;
            String reason = "";
            Instant reservedUntil = null;
            if (folder.archived()) {
                status = RequestStatus.UNAVAILABLE;
                reason = "Folder is archived";
            } else if (folder.status() == FolderStatus.MISSING) {
                status = RequestStatus.UNAVAILABLE;
                reason = "Folder is missing";
            } else if (folder.status() == FolderStatus.ON_SHELF && reserve) {
                status = RequestStatus.RESERVED;
                reservedUntil = holdUntil;
            } else if (folder.status() == FolderStatus.ON_SHELF) {
                status = RequestStatus.READY;
            } else {
                status = RequestStatus.QUEUED;
            }
            Instant updatedAt = status == RequestStatus.QUEUED ? createdAt : now;

            String requestId = UuidGenerator.generateV7().toString();
            FolderRequest request = new FolderRequest(requestId, folder.folderNumber(), requester.id(),
                    requester.displayName(), ward, priority, status, reserve, runner, reason,
                    createdAt, updatedAt, reservedUntil, null);
            requests.add(request);
            if (status == RequestStatus.RESERVED) {
                folders.set(i, folder.withReservation(requestId, reservedUntil));
                foldersDirty = true;
            }

            LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), "REQUEST_CREATED",
                    folder.folderNumber(), requester.username(), requester.displayName(), ward, runner,
                    CirculationService.location(folder), CirculationService.location(folder), createdAt,
                    "Request created with " + priority + " priority");
            logEntries.add(logEntry);
            events.add(Map.of("id", logEntry.id(), "action", "REQUEST_CREATED",
                    "folderNumber", folder.folderNumber(), "actor", requester.username(),
                    "timestamp", createdAt.toString(), "note", logEntry.note()));

            String notificationType = switch (status) {
                case RESERVED -> NotificationService.RESERVATION_READY;
                case READY -> NotificationService.REQUEST_READY;
                case UNAVAILABLE -> NotificationService.REQUEST_UNAVAILABLE;
                default -> null;
            };
            if (notificationType != null) {
                String message = switch (status) {
                    case RESERVED -> folder.folderNumber() + " is reserved for you until " + reservedUntil + ".";
                    case READY -> folder.folderNumber() + " is ready for pickup.";
                    case UNAVAILABLE -> "Request for " + folder.folderNumber()
                            + " is unavailable: " + reason + ".";
                    default -> "";
                };
                notifications.add(new Notification(UuidGenerator.generateV7().toString(), requester.id(),
                        notificationType, folder.folderNumber(), message, now, null));
            }
        }

        if (foldersDirty) {
            storage.writeList(Storage.FOLDERS, folders);
        }
        if (seeded > 0) {
            storage.writeList(Storage.REQUESTS, requests);
        }
        if (logEntries.size() > initialLogEntries) {
            storage.writeList(Storage.LOGS, logEntries);
        }
        if (seeded > 0) {
            storage.writeList(Storage.NOTIFICATIONS, notifications);
        }
        storage.appendEvents(events);
    }

    /**
     * Records the demo claims in memory and writes each file once. Same
     * targets as the service path: up to 4 claimed missing folders and 6
     * claimed overdue borrowed folders for the first demo doctor, skipping
     * folders that already carry an active claim. Restart seeds therefore
     * stay near-free instead of re-recording the same claims.
     */
    private static void seedClaims(Storage storage, Employee admin, int claimValidityDays,
                                  List<Employee> doctors) throws Exception {
        if (doctors.isEmpty()) return;
        Employee doctor = doctors.get(0);
        Instant now = Instant.now();
        LocalDate today = LocalDate.now();
        Instant expires = now.plus(claimValidityDays, ChronoUnit.DAYS);

        List<FolderRecord> folders = new ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
        List<Notification> notifications = new ArrayList<>(
                storage.readList(Storage.NOTIFICATIONS, Notification.class));
        List<LogEntry> logEntries = new ArrayList<>(
                storage.readList(Storage.LOGS, LogEntry.class));
        List<Employee> employees = storage.readList(Storage.EMPLOYEES, Employee.class);
        int initialLogEntries = logEntries.size();

        Set<String> sentToday = new HashSet<>();
        for (Notification notification : notifications) {
            if (notification.createdAt() != null
                    && LocalDate.ofInstant(notification.createdAt(), ZoneId.systemDefault()).equals(today)) {
                sentToday.add(sentKey(notification.folderNumber(), notification.type(),
                        notification.recipientEmployeeId()));
            }
        }

        List<Map<String, String>> events = new ArrayList<>();
        boolean foldersDirty = false;
        int missingClaims = 0;
        int borrowedClaims = 0;
        for (int i = 0; i < folders.size(); i++) {
            FolderRecord folder = folders.get(i);
            // Claims are demo garnish only: never claim real folders that
            // happen to live in the same directory.
            if (!folder.folderNumber().toUpperCase(Locale.ROOT).startsWith("DEMO-F-")) {
                continue;
            }
            // Already-claimed demo folders count toward the quota without
            // being recorded again, so a restart seed claims nothing new
            // instead of rotating claims onto the next folders each launch.
            boolean alreadyClaimed = folder.hasActiveClaim(now)
                    && folder.claimByEmployeeId().equals(doctor.id());
            if (folder.status() == FolderStatus.MISSING && missingClaims < 4 && alreadyClaimed) {
                missingClaims++;
                continue;
            }
            if (folder.status() == FolderStatus.BORROWED && borrowedClaims < 6 && alreadyClaimed
                    && folder.dueDate() != null && folder.dueDate().isBefore(today.minusDays(2))) {
                borrowedClaims++;
                continue;
            }
            boolean missingTarget = folder.status() == FolderStatus.MISSING && missingClaims < 4
                    && !folder.hasActiveClaim(now);
            boolean borrowedTarget = !missingTarget && folder.status() == FolderStatus.BORROWED
                    && borrowedClaims < 6 && folder.dueDate() != null && !folder.hasActiveClaim(now)
                    && folder.dueDate().isBefore(today.minusDays(2));
            if (!missingTarget && !borrowedTarget) {
                continue;
            }
            if (missingTarget) {
                missingClaims++;
            } else {
                borrowedClaims++;
            }

            FolderRecord claimed = folder.withClaim(doctor.id(), admin.username(), now, expires);
            folders.set(i, claimed);
            foldersDirty = true;

            LogEntry logEntry = new LogEntry(UuidGenerator.generateV7().toString(), "CLAIM",
                    folder.folderNumber(), admin.username(), folder.borrower(), folder.department(),
                    folder.runner(), CirculationService.location(folder), CirculationService.location(claimed),
                    now, "Claim recorded for " + doctor.displayName() + " until " + expires);
            logEntries.add(logEntry);
            events.add(Map.of("id", logEntry.id(), "action", "CLAIM",
                    "folderNumber", folder.folderNumber(), "actor", admin.username(),
                    "timestamp", now.toString(), "note", logEntry.note()));

            notifications.add(new Notification(UuidGenerator.generateV7().toString(), doctor.id(),
                    NotificationService.CLAIM_RECORDED, folder.folderNumber(),
                    "Claim recorded for " + folder.folderNumber() + ". It stays valid until " + expires + ".",
                    now, null));
            sentToday.add(sentKey(folder.folderNumber(), NotificationService.CLAIM_RECORDED, doctor.id()));

            if (missingTarget) {
                for (Employee employee : employees) {
                    if (!employee.active()) {
                        continue;
                    }
                    boolean staff = Roles.isRecordsOfficer(employee) || Roles.isAdmin(employee)
                            || Roles.RECEPTIONIST.equals(Roles.normalize(employee.role()));
                    if (!staff) {
                        continue;
                    }
                    if (sentToday.add(sentKey(folder.folderNumber(),
                            NotificationService.CLAIM_RECORDED, employee.id()))) {
                        notifications.add(new Notification(UuidGenerator.generateV7().toString(), employee.id(),
                                NotificationService.CLAIM_RECORDED, folder.folderNumber(),
                                "Missing folder " + folder.folderNumber() + " was claimed by "
                                        + doctor.displayName() + ". Verify and mark it found.",
                                now, null));
                    }
                }
            }
        }

        if (foldersDirty) {
            storage.writeList(Storage.FOLDERS, folders);
        }
        if (logEntries.size() > initialLogEntries) {
            storage.writeList(Storage.LOGS, logEntries);
        }
        if (foldersDirty) {
            storage.writeList(Storage.NOTIFICATIONS, notifications);
        }
        storage.appendEvents(events);
    }

    private static String sentKey(String folderNumber, String type, String recipientId) {
        return folderNumber.toUpperCase(Locale.ROOT) + "|" + type + "|" + recipientId;
    }

    private static List<DemoAccount> accountTemplates() {
        List<DemoAccount> accounts = new ArrayList<>(List.of(
                new DemoAccount("nurse1", "Demo Nurse One", Roles.NURSE, "DEMO-H-0005", "Ward A", "", "demo1234"),
                new DemoAccount("nurse2", "Demo Nurse Two", Roles.NURSE, "DEMO-H-0006", "Ward B", "", "demo1234"),
                new DemoAccount("clerk1", "Demo Clerk One", Roles.CLERK, "DEMO-H-0007", "Front desk", "", "demo1234"),
                new DemoAccount("doctor2", "Dr. Two", Roles.DOCTOR, "DEMO-H-0008", "Ward B",
                        "Mon-Fri 08:00-16:00", "demo1234"),
                new DemoAccount("reception2", "Demo Reception Two", Roles.RECEPTIONIST, "DEMO-H-0009",
                        "Reception", "", "demo1234"),
                new DemoAccount("nurse3", "Demo Nurse Three", Roles.NURSE, "DEMO-H-0010", "Ward C", "", "demo1234"),
                new DemoAccount("doctor3", "Dr. Three", Roles.DOCTOR, "DEMO-H-0011", "Ward C",
                        "Mon-Fri 09:00-17:00", "demo1234"),
                new DemoAccount("clerk2", "Demo Clerk Two", Roles.CLERK, "DEMO-H-0012", "Records", "", "demo1234"),
                new DemoAccount("nurse4", "Demo Nurse Four", Roles.NURSE, "DEMO-H-0013", "Ward D", "", "demo1234"),
                new DemoAccount("doctor4", "Dr. Four", Roles.DOCTOR, "DEMO-H-0014", "Ward D",
                        "Mon-Fri 08:00-17:00", "demo1234"),
                new DemoAccount("reception3", "Demo Reception Three", Roles.RECEPTIONIST, "DEMO-H-0015",
                        "Reception", "", "demo1234"),
                new DemoAccount("nurse5", "Demo Nurse Five", Roles.NURSE, "DEMO-H-0016", "Ward A", "", "demo1234"),
                new DemoAccount("clerk3", "Demo Clerk Three", Roles.CLERK, "DEMO-H-0017", "Front desk", "", "demo1234"),
                new DemoAccount("doctor5", "Dr. Five", Roles.DOCTOR, "DEMO-H-0018", "Ward B",
                        "Mon-Fri 10:00-18:00", "demo1234"),
                new DemoAccount("nurse6", "Demo Nurse Six", Roles.NURSE, "DEMO-H-0019", "Ward C", "", "demo1234"),
                new DemoAccount("clerk4", "Demo Clerk Four", Roles.CLERK, "DEMO-H-0020", "Records", "", "demo1234")));
        // Generated filler staff (56 more accounts, DEMO-H-0023..0078) so the
        // demo directory has every role represented. All use the
        // shared filler credentials documented in the user guide.
        int hospitalSequence = 23;
        for (int i = 6; i <= 25; i++) {
            accounts.add(new DemoAccount("doctor" + i, "Demo Doctor " + i, Roles.DOCTOR,
                    String.format("DEMO-H-%04d", hospitalSequence++), WARDS.get(i % WARDS.size()),
                    "Mon-Fri 08:00-17:00", "demo1234"));
        }
        for (int i = 7; i <= 26; i++) {
            accounts.add(new DemoAccount("nurse" + i, "Demo Nurse " + i, Roles.NURSE,
                    String.format("DEMO-H-%04d", hospitalSequence++), WARDS.get(i % WARDS.size()), "", "demo1234"));
        }
        for (int i = 5; i <= 14; i++) {
            accounts.add(new DemoAccount("clerk" + i, "Demo Clerk " + i, Roles.CLERK,
                    String.format("DEMO-H-%04d", hospitalSequence++), i % 2 == 0 ? "Front desk" : "Records",
                    "", "demo1234"));
        }
        for (int i = 4; i <= 6; i++) {
            accounts.add(new DemoAccount("reception" + i, "Demo Reception " + i, Roles.RECEPTIONIST,
                    String.format("DEMO-H-%04d", hospitalSequence++), "Reception", "", "demo1234"));
        }
        for (int i = 2; i <= 4; i++) {
            accounts.add(new DemoAccount("records" + i, "Demo Records Officer " + i, Roles.RECORDS_OFFICER,
                    String.format("DEMO-H-%04d", hospitalSequence++), "Records", "", "demo1234"));
        }
        return accounts;
    }

    private record DemoAccount(String username, String displayName, String role, String hospitalId,
                               String department, String schedule, String password) { }
}
