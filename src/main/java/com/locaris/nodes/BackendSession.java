package com.locaris.nodes;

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
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;

/**
 * A running node's backend session (front/back split, Problem 1 A2):
 * composed by the {@code nodes} entry points and handed to the
 * frontend-only TUI. Defined in the backend package on purpose — there
 * is deliberately no {@code TUIBackend} type in {@code com.locaris.tui};
 * the frontend consumes this session and holds no composition logic.
 * {@code localStorage} is null for store-only modes (centralized
 * client); {@code syncProvider} is null in Single Mode. The per-mode
 * {@link NodeBackend} implementations wrap this session; the frontend
 * depends on the interface, not on this record.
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
