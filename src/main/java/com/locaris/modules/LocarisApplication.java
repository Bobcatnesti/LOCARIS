package com.locaris.modules;

import com.locaris.Config;
import com.locaris.core.DemoDataSeeder;
import com.locaris.nodes.Centralized;
import com.locaris.nodes.Decentralized;
import com.locaris.nodes.Single;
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
import com.locaris.sync.remote.CentralServer;
import com.locaris.sync.remote.SharedOwner;
import com.locaris.sync.SyncStatusProvider;
import com.locaris.sync.jgit.JGitSyncService;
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

/**
 * Backend runtime for one node (front/back split): shared runtime in
 * the {@code modules} package, composes mode dependencies via
 * {@link ModeStores} into a {@link BackendSession}, owns the lifecycle
 * scheduler/instance lock/shutdown backup, and launches the
 * frontend-only TUI against the session. There is no TUI-side backend
 * type by design.
 */
public final class LocarisApplication implements AutoCloseable {
    private final Config config;
    private final NodeBackend backend;
    private final AutoCloseable syncLifecycle;
    private final ScheduledExecutorService lifecycle;
    private InstanceLock instanceLock;
    private volatile boolean closed;

    private static Thread.UncaughtExceptionHandler shutdownRaceHandler;
    private static Thread.UncaughtExceptionHandler previousUncaughtExceptionHandler;

    /**
     * Composed backend bundle (folded in from the former
     * {@code nodes/BackendSession.java} during consolidation): the
     * store, services, and sync provider for one running node,
     * wrapped by that node's own backend class before the frontend
     * sees it as a {@link NodeBackend}.
     */
    public record BackendSession(
            Config config,
            RecordStore store,
            Storage localStorage,
            SyncStatusProvider syncProvider,
            AuthenticationService authentication,
            PatientService patients,
            ShelfService shelves,
            ArchiveService archive,
            CirculationService circulation,
            DashboardService dashboard,
            EmployeeService employees,
            PolicyService policies,
            NotificationService notifications,
            MissingService missing,
            RequestService requests,
            BarcodeService barcodes
    ) implements NodeBackend {
        @Override
        public String mode() {
            return config.mode;
        }
    }

    private LocarisApplication(Config config, NodeBackend backend, AutoCloseable syncLifecycle) {
        this.config = config;
        this.backend = backend;
        this.syncLifecycle = syncLifecycle;
        this.lifecycle = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "locaris-lifecycle");
            thread.setDaemon(true);
            return thread;
        });
        this.lifecycle.scheduleAtFixedRate(this::runLifecycle, 24, 24, TimeUnit.HOURS);
    }

    public static LocarisApplication initialize(Config config) throws IOException {
        // Concurrent instances on one data directory: the first starter
        // (lock holder) becomes the shared owner serving its store on
        // loopback; later starters attach as clients to that owner, so
        // whole-file writes stay serialized on one store. Centralized
        // clients have no local store to share and keep the exclusive lock.
        Files.createDirectories(config.dataDirectory());
        boolean centralized = config.isCentralizedMode();
        InstanceLock lock = centralized
                ? acquireSingleInstanceLock(config.dataDirectory())
                : tryAcquireSingleInstanceLock(config.dataDirectory());
        boolean owner = lock != null && !centralized;
        ModeStores.Composed composed = null;
        AutoCloseable lifecycle = null;
        try {
            Clock clock = Clock.systemDefaultZone();
            if (owner || centralized) {
                composed = ModeStores.create(config);
            } else {
                try {
                    composed = SharedOwner.clientComposed(config);
                } catch (IOException attachFailure) {
                    // Owner died before publishing its endpoint: take over
                    // as owner instead of failing a starter that can serve.
                    InstanceLock takeover = tryAcquireSingleInstanceLock(config.dataDirectory());
                    if (takeover == null) {
                        throw attachFailure;
                    }
                    lock = takeover;
                    owner = true;
                    composed = ModeStores.create(config);
                }
            }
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
            // Start background JGit sync only now: storage is initialized
            // and demo seeding has finished, so a scheduled commit can
            // never capture half-seeded state (S12).
            if (composed.syncProvider() instanceof JGitSyncService jgitSync) {
                jgitSync.startScheduled(config.syncIntervalMinutes);
            }
            // Owner: publish the loopback endpoint last (after seeding and
            // scheduled sync start), so attached instances never observe
            // half-initialized state.
            lifecycle = composed.syncLifecycle();
            if (owner && composed.localStorage() != null) {
                CentralServer ownerServer = SharedOwner.startOwner(composed.store(), config.dataDirectory());
                // Stop accepting attached writes BEFORE the sync lifecycle's
                // final commit, so the closing commit captures them.
                lifecycle = SharedOwner.composite(ownerServer, lifecycle);
            }
            BarcodeService barcodes = new BarcodeService(config.dataDirectory(), archive);
            missing.applyLifecycle();
            requests.refresh();
            Logs.log("Mode " + config.mode + " storage initialized at " + config.dataDirectory());
            BackendSession session = new BackendSession(config, storage, composed.localStorage(),
                    composed.syncProvider(), authentication, patients, shelves, archive, circulation,
                    dashboard, employees, policies, notifications, missing, requests, barcodes);
            // One UI, per-mode backend: wrap the shared session in the
            // node backend for this mode before handing it to the frontend.
            NodeBackend backend = switch (config.mode) {
                case "single" -> new Single(session);
                case "decentralized" -> new Decentralized(session);
                case "centralized" -> new Centralized(session);
                default -> throw new IllegalArgumentException("Unknown LOCARIS mode: " + config.mode);
            };
            LocarisApplication application = new LocarisApplication(config, backend, lifecycle);
            application.instanceLock = lock;
            return application;
        } catch (IOException | RuntimeException | Error failure) {
            // Release the lock on any startup failure after acquisition;
            // otherwise an in-JVM caller stays locked out until GC/exit.
            AutoCloseable toClose = lifecycle != null ? lifecycle
                    : (composed == null ? null : composed.syncLifecycle());
            if (toClose != null) {
                try {
                    toClose.close();
                } catch (Exception closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            try {
                if (lock != null) {
                    lock.close();
                }
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /** Holds the per-data-directory lock for the lifetime of the process. */
    public static final class InstanceLock implements AutoCloseable {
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

    public static InstanceLock acquireSingleInstanceLock(Path dataDir) throws IOException {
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

    /**
     * Non-blocking lock attempt for shared-local modes: returns the lock
     * when this starter becomes the owner, or null when another instance
     * (process or same JVM) already holds it and this starter attaches.
     */
    public static InstanceLock tryAcquireSingleInstanceLock(Path dataDir) throws IOException {
        Path lockFile = dataDir.resolve("locaris.lock");
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException sameJvm) {
                channel.close();
                return null;
            }
            if (lock == null) {
                channel.close();
                return null;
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

    /** The per-mode backend this runtime composed (the frontend's only backend view). */
    public NodeBackend backend() {
        return backend;
    }

    /**
     * Interactive-terminal detection for TUI launches. {@code System.console()}
     * is null under pseudoconsole hosts (Windows Terminal / VS Code
     * terminal) because the JVM sees their ConPTY pipes as non-console
     * streams, even though keystrokes and queries flow normally there;
     * those hosts mark themselves with {@code WT_SESSION} /
     * {@code TERM_PROGRAM} in the environment.
     */
    public static boolean hasInteractiveTerminal() {
        return System.console() != null
                || nonBlankEnv("WT_SESSION")
                || nonBlankEnv("TERM_PROGRAM");
    }

    private static boolean nonBlankEnv(String name) {
        String value = System.getenv(name);
        return value != null && !value.isBlank();
    }

    /** Shared no-terminal refusal text (Main checks early, before any seeding). */
    public static final String NO_TERMINAL_MESSAGE =
            "No interactive terminal detected. LOCARIS is a terminal "
                    + "UI and must be launched from a terminal window (PowerShell/Windows Terminal, "
                    + "macOS Terminal, or a Linux terminal) so it can read keyboard input.";

    public void run() {
        if (!hasInteractiveTerminal()) {
            throw new IllegalStateException(NO_TERMINAL_MESSAGE);
        }
        installShutdownRaceGuard();
        // Frontend boundary: the TUI receives only the backend session.
        LocarisTui tui = new LocarisTui(backend);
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
            backend.missing().applyLifecycle();
            backend.requests().refresh();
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
        // Stop the lifecycle scheduler first and let any in-flight pass
        // finish, so no background write can land after sync close,
        // the shutdown backup, or lock release to a next process.
        lifecycle.shutdownNow();
        try {
            if (!lifecycle.awaitTermination(5, TimeUnit.SECONDS)) {
                Logs.error("Lifecycle pass did not finish within 5s during shutdown; "
                        + "proceeding with close anyway", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (syncLifecycle != null) {
            try {
                syncLifecycle.close();
            } catch (Exception e) {
                Logs.error("Unable to close sync lifecycle", e);
            }
        }
        if (shutdownRaceHandler != null
                && Thread.getDefaultUncaughtExceptionHandler() == shutdownRaceHandler) {
            Thread.setDefaultUncaughtExceptionHandler(previousUncaughtExceptionHandler);
        }
        if (backend.localStorage() != null) {
            try {
                backend.localStorage().backup();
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
