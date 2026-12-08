package com.locaris.core;

import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.auth.EmployeeInitializer;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.DashboardService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;
import com.locaris.tui.LocarisTui;
import com.williamcallahan.tui4j.compat.bubbletea.Program;

import java.io.IOException;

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

    private LocarisApplication(Config config, Storage storage, AuthenticationService authentication,
                               PatientService patients, ShelfService shelves, ArchiveService archive,
                               CirculationService circulation, DashboardService dashboard) {
        this.config = config;
        this.storage = storage;
        this.authentication = authentication;
        this.patients = patients;
        this.shelves = shelves;
        this.archive = archive;
        this.circulation = circulation;
        this.dashboard = dashboard;
    }

    public static LocarisApplication initialize(Config config) throws IOException {
        if (!config.isSingleMode()) {
            throw new UnsupportedOperationException("Only Single Mode is implemented in this release.");
        }
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();
        AuthenticationService authentication = new AuthenticationService(storage);
        EmployeeInitializer.ensureDefaultEmployee(authentication);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        Logs.log("Single Mode storage initialized at " + storage.getDataDirectory());
        return new LocarisApplication(config, storage, authentication, patients, shelves, archive, circulation, dashboard);
    }

    public void run() {
        LocarisTui tui = new LocarisTui(config, storage, authentication, patients, shelves, archive, circulation, dashboard);
        new Program(tui).withAltScreen().run();
    }

    @Override
    public void close() {
        try {
            storage.backup();
        } catch (IOException e) {
            Logs.error("Unable to create shutdown backup", e);
        }
    }
}
