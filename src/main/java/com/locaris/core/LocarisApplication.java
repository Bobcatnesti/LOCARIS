package com.locaris.core;

import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.auth.EmployeeInitializer;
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
import com.locaris.tui.LocarisTui;
import com.williamcallahan.tui4j.compat.bubbletea.Program;

import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Composes Single Mode dependencies and owns the application lifecycle. */
public final class LocarisApplication implements AutoCloseable {
    private final Config config;
    private final Storage storage;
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

    private LocarisApplication(Config config, Storage storage, AuthenticationService authentication,
                               PatientService patients, ShelfService shelves, ArchiveService archive,
                               CirculationService circulation, DashboardService dashboard,
                               EmployeeService employees, PolicyService policies,
                               NotificationService notifications, MissingService missing,
                               RequestService requests, BarcodeService barcodes) {
        this.config = config;
        this.storage = storage;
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
        if (!config.isSingleMode()) {
            throw new UnsupportedOperationException("Only Single Mode is implemented in this release.");
        }
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();
        AuthenticationService authentication = new AuthenticationService(storage);
        EmployeeService employees = new EmployeeService(storage);
        EmployeeInitializer.ensureDefaultEmployee(employees);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        Clock clock = Clock.systemDefaultZone();
        PolicyService policies = new PolicyService(storage, clock);
        policies.load();
        ArchiveService archive = new ArchiveService(storage, patients, shelves, clock, policies);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves, policies, archive, clock);
        NotificationService notifications = new NotificationService(storage, clock);
        MissingService missing = new MissingService(storage, archive, notifications, policies, clock);
        RequestService requests = new RequestService(storage, archive, policies, notifications, clock);
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(storage.getDataDirectory(), archive);
        missing.applyLifecycle();
        requests.refresh();
        Logs.log("Single Mode storage initialized at " + storage.getDataDirectory());
        return new LocarisApplication(config, storage, authentication, patients, shelves, archive, circulation,
                dashboard, employees, policies, notifications, missing, requests, barcodes);
    }

    public void run() {
        LocarisTui tui = new LocarisTui(config, storage, authentication, patients, shelves, archive, circulation,
                dashboard, employees, policies, notifications, missing, requests, barcodes);
        new Program(tui).withAltScreen().run();
    }

    private void runLifecycle() {
        try {
            missing.applyLifecycle();
            requests.refresh();
        } catch (Exception failure) {
            Logs.error("Scheduled missing/reminder/queue lifecycle failed", failure);
        }
    }

    @Override
    public void close() {
        lifecycle.shutdownNow();
        try {
            storage.backup();
        } catch (IOException e) {
            Logs.error("Unable to create shutdown backup", e);
        }
    }
}
