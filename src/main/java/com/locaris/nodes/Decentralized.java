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
 * Decentralized mode is itself the backend for its node: local storage
 * inside a JGit working tree with a sync provider (commit /
 * fetch-merge / push). The one shared frontend runs against this class
 * through {@link NodeBackend} exactly as it runs against the single and
 * centralized-client backends.
 */
public final class Decentralized implements NodeBackend {
    private final LocarisApplication.BackendSession session;

    public Decentralized(LocarisApplication.BackendSession session) {
        this.session = Objects.requireNonNull(session, "session");
        // Owner shape: JGit store + local storage + JGit sync provider.
        // Attached shape (concurrent instance): store-only over the
        // shared owner's loopback store; sync runs only on the owner.
        boolean ownerShape = session.localStorage() != null && session.syncProvider() != null;
        boolean attachedShape = session.localStorage() == null && session.syncProvider() != null;
        if (!ownerShape && !attachedShape) {
            throw new IllegalArgumentException(
                    "Decentralized backend requires a JGit owner session or a shared-owner store (attached).");
        }
    }

    /** Decentralized mode entry point; composition lives in ModeStores/JGitMode. */
    public static void start(Config config) throws IOException {
        try (LocarisApplication application = LocarisApplication.initialize(config)) {
            application.run();
        }
    }

    @Override
    public String mode() {
        return "decentralized";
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
