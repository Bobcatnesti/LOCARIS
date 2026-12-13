package com.locaris.core;

import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.auth.EmployeeInitializer;
import com.locaris.modules.auth.PasswordService;
import com.locaris.services.ArchiveService;
import com.locaris.services.BarcodeService;
import com.locaris.services.CirculationService;
import com.locaris.services.DashboardService;
import com.locaris.services.EmployeeService;
import com.locaris.services.MissingService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.RequestService;
import com.locaris.services.ShelfService;
import com.locaris.storage.ModeStores;
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;
import com.locaris.tui.LocarisTui;
import com.williamcallahan.tui4j.compat.bubbletea.Program;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Composes mode dependencies (via {@link ModeStores}) and owns the application lifecycle. */
public final class LocarisApplication implements AutoCloseable {
    private final Config config;
    private final RecordStore store;
    private final Storage localStorage;
    private final SyncStatusProvider syncProvider;
    private final AutoCloseable syncLifecycle;
    private final AuthenticationService authentication;
    private final PatientService patients;
    private final ShelfService shelves;
    private final ArchiveService archive;
    private final CirculationService circulation;
    private final DashboardService dashboard;
    private final EmployeeService employees;
    private final PolicyService policies;
    private final NotificationService notifications;
    private final MissingService missing;
    private final RequestService requests;
    private final BarcodeService barcodes;
    private final ScheduledExecutorService lifecycle;
    private InstanceLock instanceLock;
    private volatile boolean closed;

    private static Thread.UncaughtExceptionHandler shutdownRaceHandler;
    private static Thread.UncaughtExceptionHandler previousUncaughtExceptionHandler;

    private LocarisApplication(Config config, ModeStores.Composed composed, AuthenticationService authentication,
                               PatientService patients, ShelfService shelves, ArchiveService archive,
                               CirculationService circulation, DashboardService dashboard,
                               EmployeeService employees, PolicyService policies,
                               NotificationService notifications, MissingService missing,
                               RequestService requests, BarcodeService barcodes) {
        this.config = config;
        this.store = composed.store();
        this.localStorage = composed.localStorage();
        this.syncProvider = composed.syncProvider();
        this.syncLifecycle = composed.syncLifecycle();
        this.authentication = authentication;
        this.patients = patients;
        this.shelves = shelves;
        this.archive = archive;
        this.circulation = circulation;
        this.dashboard = dashboard;
        this.employees = employees;
        this.policies = policies;
        this.notifications = notifications;
        this.missing = missing;
        this.requests = requests;
        this.barcodes = barcodes;
        this.lifecycle = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "locaris-lifecycle");
            thread.setDaemon(true);
            return thread;
        });
        this.lifecycle.scheduleAtFixedRate(this::runLifecycle, 24, 24, TimeUnit.HOURS);
    }

    public static LocarisApplication initialize(Config config) throws IOException {
        // Single instance per data directory: a second process would race
        // the JSON writes. Fail fast with a clear message instead. The lock
        // is taken before storage.initialize() so a refused launch does not
        // even write a backup snapshot.
        Files.createDirectories(config.dataDirectory());
        InstanceLock lock = acquireSingleInstanceLock(config.dataDirectory());
        ModeStores.Composed composed = null;
        try {
            Clock clock = Clock.systemDefaultZone();
            composed = ModeStores.create(config);
            RecordStore storage = composed.store();
            if (composed.localStorage() != null) {
                composed.localStorage().initialize();
            }
            if (config.isDemoMode() && composed.localStorage() == null) {
                Logs.log("Demo seeding skipped: mode " + config.mode
                        + " has no local storage to seed; seed the authoritative node instead.");
            }
            if (config.isDemoMode() && composed.localStorage() != null) {
                // Demo mode: generate the deterministic fictional dataset so the
                // app is explorable immediately. Production mode starts empty
                // (bootstrap administrator only) and real records are added
                // manually through the TUI. Seeding is idempotent and runs
                // under the instance lock already held above.
                try {
                    DemoDataSeeder.seedLocked(config.dataDirectory());
                } catch (IOException failure) {
                    throw failure;
                } catch (Exception failure) {
                    throw new IOException("Demo data seeding failed", failure);
                }
            }
            AuthenticationService authentication = new AuthenticationService(storage, new PasswordService(), clock);
            EmployeeService employees = new EmployeeService(storage, null, clock);
            EmployeeInitializer.ensureDefaultEmployee(employees);
            PatientService patients = new PatientService(storage, clock);
            ShelfService shelves = new ShelfService(storage, clock);
            PolicyService policies = new PolicyService(storage, clock);
            policies.load();
            ArchiveService archive = new ArchiveService(storage, patients, shelves, clock, policies);
            CirculationService circulation = new CirculationService(storage, archive, clock, policies);
            DashboardService dashboard = new DashboardService(storage, shelves, policies, archive, clock);
            NotificationService notifications = new NotificationService(storage, clock);
            MissingService missing = new MissingService(storage, archive, notifications, policies, clock);
            RequestService requests = new RequestService(storage, archive, policies, notifications, clock);
            circulation.setRequestHook(requests);
            BarcodeService barcodes = new BarcodeService(config.dataDirectory(), archive);
            missing.applyLifecycle();
            requests.refresh();
            Logs.log("Mode " + config.mode + " storage initialized at " + config.dataDirectory());
            LocarisApplication application = new LocarisApplication(config, composed, authentication, patients, shelves,
                    archive, circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);
            application.instanceLock = lock;
            return application;
        } catch (IOException | RuntimeException | Error failure) {
            // Release the lock on any startup failure after acquisition;
            // otherwise an in-JVM caller stays locked out until GC/exit.
            if (composed != null && composed.syncLifecycle() != null) {
                try {
                    composed.syncLifecycle().close();
                } catch (Exception closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            try {
                lock.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /** Holds the per-data-directory lock for the lifetime of the process. */
    static final class InstanceLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        InstanceLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() throws IOException {
            try {
                lock.release();
            } finally {
                channel.close();
            }
        }
    }

    static InstanceLock acquireSingleInstanceLock(Path dataDir) throws IOException {
        Path lockFile = dataDir.resolve("locaris.lock");
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        String alreadyRunning = "LOCARIS is already running for data directory " + dataDir
                + ". Close the other terminal window first.";
        try {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                throw new IOException(alreadyRunning, e);
            }
            if (lock == null) {
                throw new IOException(alreadyRunning);
            }
            return new InstanceLock(channel, lock);
        } catch (IOException | RuntimeException failure) {
            closeQuietly(channel, failure);
            throw failure;
        }
    }

    private static void closeQuietly(FileChannel channel, Throwable primary) {
        try {
            channel.close();
        } catch (IOException closeFailure) {
            primary.addSuppressed(closeFailure);
        }
    }

    public void run() {
        if (System.console() == null) {
            throw new IllegalStateException("No interactive terminal detected. LOCARIS is a terminal "
                    + "UI and must be launched from a terminal window (PowerShell/Windows Terminal, "
                    + "macOS Terminal, or a Linux terminal) so it can read keyboard input.");
        }
        installShutdownRaceGuard();
        LocarisTui tui = new LocarisTui(config, store, authentication, patients, shelves, archive, circulation,
                dashboard, employees, policies, notifications, missing, requests, barcodes);
        if (syncProvider != null) {
            tui.setSyncStatusProvider(syncProvider);
        }
        new Program(tui).withAltScreen().run();
    }

    /**
     * Guards against a tui4j shutdown race: while the program is exiting, the
     * JLine console pump can still deliver a resize event, and tui4j's
     * {@code CommandExecutor} then rejects it because its executor is already
     * shut down. That {@code RejectedExecutionException} dies uncaught in the
     * pump thread and prints a stack trace after the UI has already closed.
     * Only that exact failure is suppressed (and logged); everything else
     * keeps the default uncaught-exception behavior.
     */
    static void installShutdownRaceGuard() {
        if (shutdownRaceHandler == null) {
            previousUncaughtExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
            shutdownRaceHandler = (thread, error) -> {
                if (isBenignCommandExecutorShutdownRace(error)) {
                    try {
                        Logs.log("Suppressed tui4j command-executor shutdown race in "
                                + thread.getName() + ": " + error);
                    } catch (RuntimeException ignored) {
                        // Logging must never break thread teardown.
                    }
                    return;
                }
                if (previousUncaughtExceptionHandler != null) {
                    previousUncaughtExceptionHandler.uncaughtException(thread, error);
                } else {
                    error.printStackTrace();
                }
            };
        }
        Thread.setDefaultUncaughtExceptionHandler(shutdownRaceHandler);
    }

    /** True only for a rejected command execution from tui4j's CommandExecutor. */
    public static boolean isBenignCommandExecutorShutdownRace(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (!(cause instanceof java.util.concurrent.RejectedExecutionException)) {
                continue;
            }
            for (StackTraceElement frame : cause.getStackTrace()) {
                if (frame.getClassName().equals("com.williamcallahan.tui4j.runtime.CommandExecutor")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void runLifecycle() {
        try {
            missing.applyLifecycle();
            requests.refresh();
        } catch (Exception | Error failure) {
            // An Error escaping scheduleAtFixedRate would silently cancel
            // every future run; log it and let the next cycle proceed.
            Logs.error("Scheduled missing/reminder/queue lifecycle failed", failure);
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (syncLifecycle != null) {
            try {
                syncLifecycle.close();
            } catch (Exception e) {
                Logs.error("Unable to close sync lifecycle", e);
            }
        }
        lifecycle.shutdownNow();
        try {
            // Let an in-flight lifecycle pass finish before backing up and
            // releasing the instance lock to a possible next process.
            lifecycle.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (shutdownRaceHandler != null
                && Thread.getDefaultUncaughtExceptionHandler() == shutdownRaceHandler) {
            Thread.setDefaultUncaughtExceptionHandler(previousUncaughtExceptionHandler);
        }
        if (localStorage != null) {
            try {
                localStorage.backup();
            } catch (IOException e) {
                Logs.error("Unable to create shutdown backup", e);
            }
        }
        if (instanceLock != null) {
            try {
                instanceLock.close();
            } catch (IOException e) {
                Logs.error("Unable to release single-instance lock", e);
            }
        }
    }
}
