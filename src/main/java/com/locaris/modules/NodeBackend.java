package com.locaris.modules;

import com.locaris.Config;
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
import com.locaris.nodes.Centralized;
import com.locaris.nodes.Decentralized;
import com.locaris.nodes.Single;
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;

/**
 * The backend contract the single shared UI runs against (modular
 * nodes): each operating mode supplies its own implementation —
 * {@link Single} (local files), {@link Decentralized}
 * (JGit-synced local store), {@link Centralized} (remote master
 * store) — while the frontend ({@code com.locaris.tui}) depends only on
 * this interface and never on a mode. There is deliberately no
 * {@code TUIBackend} type in the frontend package.
 */
public interface NodeBackend {
    /** Operating mode this backend serves: {@code single}, {@code decentralized}, or {@code centralized}. */
    String mode();

    Config config();

    RecordStore store();

    /** Local storage for backup/initialization; null for store-only backends (centralized client). */
    Storage localStorage();

    /** Sync status for the Sync screen; null in Single Mode. */
    SyncStatusProvider syncProvider();

    AuthenticationService authentication();

    PatientService patients();

    ShelfService shelves();

    ArchiveService archive();

    CirculationService circulation();

    DashboardService dashboard();

    EmployeeService employees();

    PolicyService policies();

    NotificationService notifications();

    MissingService missing();

    RequestService requests();

    BarcodeService barcodes();
}
