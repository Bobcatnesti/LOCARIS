package com.locaris.nodes;

import com.locaris.Config;
import com.locaris.modules.LocarisApplication;
import com.locaris.modules.NodeBackend;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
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
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;

import java.io.IOException;
import java.util.Objects;

/**
 * Centralized mode is itself the backend for its node. In client role
 * this class is the backend session the shared frontend runs against
 * (services over the master's remote store; no local storage to
 * initialize or back up). In master role it serves records only via
 * {@code sync.remote.CentralServer} and runs no UI/backend session.
 * The same frontend runs against this class through
 * {@link NodeBackend} exactly as it runs against Single/Decentralized.
 */
public final class Centralized implements NodeBackend {
    private final LocarisApplication.BackendSession session;

    public Centralized(LocarisApplication.BackendSession session) {
        this.session = Objects.requireNonNull(session, "session");
        if (session.localStorage() != null) {
            throw new IllegalArgumentException(
                    "Centralized client backend is store-only (localStorage must be null).");
        }
        if (session.syncProvider() == null) {
            throw new IllegalArgumentException(
                    "Centralized client backend requires a sync provider (RemoteRecordStore).");
        }
    }

    /** Centralized mode entry point: master serves records; client runs the normal frontend. */
    public static void start(Config config) throws IOException {
        if (config.isCentralizedClient()) {
            try (LocarisApplication application = LocarisApplication.initialize(config)) {
                application.run();
            }
            return;
        }
        // Automatic failover: explicit standby role, or a master started
        // with an explicit candidate list, runs election/replication
        // instead of a bare server (single-master setups are unchanged).
        if (config.isCentralizedStandby() || config.masterHostsConfigured()) {
            com.locaris.sync.remote.FailoverService.startBlocking(config);
            return;
        }
        com.locaris.sync.remote.CentralServer.start(config);
    }

    @Override
    public String mode() {
        return "centralized";
    }

    @Override
    public Config config() {
        return session.config();
    }

    @Override
    public RecordStore store() {
        return session.store();
    }

    @Override
    public Storage localStorage() {
        return session.localStorage();
    }

    @Override
    public SyncStatusProvider syncProvider() {
        return session.syncProvider();
    }

    @Override
    public AuthenticationService authentication() {
        return session.authentication();
    }

    @Override
    public PatientService patients() {
        return session.patients();
    }

    @Override
    public ShelfService shelves() {
        return session.shelves();
    }

    @Override
    public ArchiveService archive() {
        return session.archive();
    }

    @Override
    public CirculationService circulation() {
        return session.circulation();
    }

    @Override
    public DashboardService dashboard() {
        return session.dashboard();
    }

    @Override
    public EmployeeService employees() {
        return session.employees();
    }

    @Override
    public PolicyService policies() {
        return session.policies();
    }

    @Override
    public NotificationService notifications() {
        return session.notifications();
    }

    @Override
    public MissingService missing() {
        return session.missing();
    }

    @Override
    public RequestService requests() {
        return session.requests();
    }

    @Override
    public BarcodeService barcodes() {
        return session.barcodes();
    }
}
