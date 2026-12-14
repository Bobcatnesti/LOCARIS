package com.locaris.tui;

import com.locaris.Config;
import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
import static com.locaris.tui.TuiRender.fitRight;
import static com.locaris.tui.TuiRender.renderFullWidth;
import static com.locaris.tui.TuiRender.truncateVisible;
import static com.locaris.tui.TuiRender.visibleWidth;
import com.locaris.models.DashboardStats;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.Notification;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.models.LogEntry;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.LocarisApplication;
import com.locaris.modules.NodeBackend;
import com.locaris.tui.screens.ArchiveScreen;
import com.locaris.tui.screens.CandidatesScreen;
import com.locaris.tui.screens.EmployeesScreen;
import com.locaris.tui.screens.AuthScreen;
import com.locaris.tui.screens.CirculationScreen;
import com.locaris.tui.screens.FindScreen;
import com.locaris.tui.forms.EmployeeForm;
import com.locaris.tui.forms.FormEngine;
import com.locaris.tui.forms.PatientForm;
import com.locaris.tui.forms.PolicyForm;
import com.locaris.tui.forms.ReleaseForm;
import com.locaris.tui.forms.RequestForm;
import com.locaris.tui.forms.ShelfForm;
import com.locaris.tui.screens.InboxScreen;
import com.locaris.tui.screens.LogsScreen;
import com.locaris.tui.screens.MissingScreen;
import com.locaris.tui.screens.PatientsScreen;
import com.locaris.tui.screens.RequestsScreen;
import com.locaris.tui.screens.ShelvesScreen;
import com.locaris.tui.screens.SyncScreen;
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
import com.locaris.utils.Validation;
import com.williamcallahan.tui4j.compat.bubbletea.Command;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.Message;
import com.williamcallahan.tui4j.compat.bubbletea.Model;
import com.williamcallahan.tui4j.compat.bubbletea.QuitMessage;
import com.williamcallahan.tui4j.compat.bubbletea.UpdateResult;
import com.williamcallahan.tui4j.compat.bubbletea.WindowSizeMessage;
import com.williamcallahan.tui4j.compat.bubbles.cursor.Cursor;
import com.williamcallahan.tui4j.compat.bubbles.table.Column;
import com.williamcallahan.tui4j.compat.bubbles.table.Row;
import com.williamcallahan.tui4j.compat.bubbles.table.Styles;
import com.williamcallahan.tui4j.compat.bubbles.table.Table;
import com.williamcallahan.tui4j.compat.bubbles.textinput.EchoMode;
import com.williamcallahan.tui4j.compat.bubbles.textinput.TextInput;
import com.williamcallahan.tui4j.compat.lipgloss.Join;
import com.williamcallahan.tui4j.compat.lipgloss.Position;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Single Mode TUI. It follows TUI4J's Bubble Tea model/update/view loop and
 * keeps business operations in services so the UI remains replaceable.
 */
public final class LocarisTui implements Model {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private static final List<ScreenDef> ALL_SCREENS = List.of(
            new ScreenDef(ScreenId.FIND, "Find folder"),
            new ScreenDef(ScreenId.CHECKOUT, "Check out"),
            new ScreenDef(ScreenId.RETURN, "Return"),
            new ScreenDef(ScreenId.TRANSFER, "Ward transfer"),
            new ScreenDef(ScreenId.REQUESTS, "Request queue"),
            new ScreenDef(ScreenId.SHELVES, "Shelf capacity"),
            new ScreenDef(ScreenId.ARCHIVE, "Archive"),
            new ScreenDef(ScreenId.LOGS, "Logs"),
            new ScreenDef(ScreenId.PATIENTS, "Patients"),
            new ScreenDef(ScreenId.EMPLOYEES, "Employees"),
            new ScreenDef(ScreenId.SYNC, "Sync status"));

    public enum FormKind { NONE, PATIENT, SHELF, CHECKOUT, RETURN, TRANSFER, EMPLOYEE, POLICY, REQUEST, RELEASE }
    enum Overlay { NONE, MISSING, INBOX, REQUESTS, CANDIDATES }
    private enum PendingAction { NONE, DELETE_PATIENT, DELETE_SHELF, DELETE_FOLDER, DISCARD_FORM }

    private final Config config;
    private final RecordStore storage;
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
    private final DashboardCards dashboardCards;
    private final NodeBackend backend;
    private final TableBuilder tables;
    private final ScreenContext screenContext;
    SyncStatusProvider syncProvider;

    private final AuthScreen authScreen = new AuthScreen();
    Employee user;

    int width = 120;
    int height = 34;
    int screen;
    boolean contentZone;
    boolean queryFocused;
    boolean tableFocused;
    TextInput queryInput;
    final FormEngine forms = new FormEngine();
    private PendingAction pendingAction = PendingAction.NONE;
    private String pendingShortcut;
    int tableCursor;
    String notice = "";
    Style noticeStyle = TuiStyles.HELP;
    Overlay overlay = Overlay.NONE;
    int missingTab;
    private boolean startupKeySeen;
    final Set<String> candidateSelection = new LinkedHashSet<>();
    private int extraTableRows;
    private boolean compactLayout;
    private boolean ultraLayout;

    /**
     * Frontend boundary (front/back split): the TUI is frontend only and
     * runs against whichever per-mode {@link NodeBackend} the node entry
     * point composed (single / decentralized / centralized client) — the
     * same UI code for every architecture. It does not compose backend
     * services itself and never branches on the backend's mode.
     */
    public LocarisTui(NodeBackend backend) {
        this.config = backend.config();
        this.storage = backend.store();
        this.authentication = backend.authentication();
        this.patients = backend.patients();
        this.shelves = backend.shelves();
        this.archive = backend.archive();
        this.circulation = backend.circulation();
        this.dashboard = backend.dashboard();
        this.employees = backend.employees();
        this.policies = backend.policies();
        this.notifications = backend.notifications();
        this.missing = backend.missing();
        this.requests = backend.requests();
        this.barcodes = backend.barcodes();
        this.syncProvider = backend.syncProvider();
        this.backend = backend;
        this.screenContext = new ScreenContext(this);
        this.tables = new TableBuilder(this, this.screenContext);
        this.dashboardCards = new DashboardCards(backend.dashboard(), backend.notifications());
        setupAuth(AuthScreen.AuthView.LOGIN);
        setupQueryInput();
    }

    /**
     * Test/legacy harness constructor: adapts the former 14-service
     * wiring into a {@link LocarisApplication.BackendSession}. Production code must use
     * {@link #LocarisTui(NodeBackend)} via the node entry points.
     */
    public LocarisTui(Config config, RecordStore storage, AuthenticationService authentication, PatientService patients,
                      ShelfService shelves, ArchiveService archive, CirculationService circulation,
                      DashboardService dashboard, EmployeeService employees, PolicyService policies,
                      NotificationService notifications, MissingService missing, RequestService requests,
                      BarcodeService barcodes) {
        this(new LocarisApplication.BackendSession(config, storage,
                storage instanceof Storage local ? local : null, null,
                authentication, patients, shelves, archive, circulation, dashboard, employees,
                policies, notifications, missing, requests, barcodes));
    }

    /**
     * The signed-in role's menu (Phase 2): Shelf/Patient management needs
     * {@code MANAGE_FOLDERS}, Archive needs {@code ARCHIVE}, Employees is
     * administrator-only. Hidden screens have no digit jump, no Alt
     * shortcut, and no footer hint for that role.
     */
    private List<ScreenDef> visibleScreens() {
        if (user == null) {
            return ALL_SCREENS;
        }
        var capabilities = Capability.of(user);
        return ALL_SCREENS.stream()
                .filter(def -> switch (def.id()) {
                    case SHELVES, PATIENTS -> capabilities.contains(Capability.MANAGE_FOLDERS);
                    case ARCHIVE -> capabilities.contains(Capability.ARCHIVE);
                    case EMPLOYEES -> capabilities.contains(Capability.MANAGE_EMPLOYEES);
                    case SYNC -> syncProvider != null
                            && capabilities.contains(Capability.VIEW_SYNC_STATUS);
                    default -> true;
                })
                .toList();
    }

    /** The screen at the current visible-menu index ({@link #screen} is that index). */
    ScreenId currentScreenId() {
        List<ScreenDef> visible = visibleScreens();
        int index = Math.max(0, Math.min(visible.size() - 1, screen));
        return visible.get(index).id();
    }

    /** The running node's backend (visible to same-package screens via ScreenContext). */
    NodeBackend backend() {
        return backend;
    }

    /** Installs the mode's sync provider (null in Single Mode hides the Sync screen). */
    public void setSyncStatusProvider(SyncStatusProvider provider) {
        this.syncProvider = provider;
    }

    private int screenIndex(ScreenId id) {
        List<ScreenDef> visible = visibleScreens();
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).id() == id) {
                return i;
            }
        }
        return 0;
    }

    private void jumpToScreen(ScreenId id) {
        setScreen(screenIndex(id), true);
    }

    /** Display label for the running backend's mode (title/subtitle only; no mode branching). */
    String modeLabel() {
        return switch (config.mode) {
            case "decentralized" -> "Decentralized Mode";
            case "centralized" -> "Centralized Mode";
            default -> "Single Mode";
        };
    }

    @Override
    public Command init() {
        return Command.batch(Command.setWindowTitle("LOCARIS — " + modeLabel()), Cursor::blink);
    }

    @Override
    public UpdateResult<? extends Model> update(Message message) {
        tables.clearRenderCaches();
        if (message instanceof WindowSizeMessage size) {
            width = Math.max(1, size.width());
            height = Math.max(1, size.height());
            resizeTable();
            return UpdateResult.from(this);
        }
        if (!(message instanceof KeyPressMessage keyMessage)) {
            return forwardToFocusedInput(message);
        }
        String key = keyMessage.key();
        if (!startupKeySeen) {
            startupKeySeen = true;
            if (isSpuriousStartupRune(keyMessage)) {
                // The terminal's reply to the startup cursor-position query
                // (ESC[row;colR) can leak its final 'R' as a typed rune.
                return UpdateResult.from(this);
            }
        }
        if ("ctrl+c".equals(key)) {
            return UpdateResult.from(this, QuitMessage::new);
        }
        TextInput before = focusedInput();
        UpdateResult<? extends Model> result = user == null
                ? authScreen.update(screenContext, keyMessage, key)
                : updateApplication(keyMessage, key);
        return restartBlinkIfFocusChanged(before, result);
    }

    /**
     * If this keypress moved focus to a different input and the handler did
     * not already return a command (focus commands are discarded at most
     * call sites), start that input's blink loop so its cursor blinks too.
     */
    private UpdateResult<? extends Model> restartBlinkIfFocusChanged(
            TextInput before, UpdateResult<? extends Model> result) {
        TextInput after = focusedInput();
        if (after == null || after == before) {
            return result;
        }
        Command command = result.command();
        if (command != null && !Command.isNone(command)) {
            return result;
        }
        return new UpdateResult<>(result.model(), after.cursor().blinkCommand());
    }

    /** True for a lone unmodified 'R' rune, as leaked by a cursor-position reply. */
    private static boolean isSpuriousStartupRune(KeyPressMessage message) {
        char[] runes = message.runes();
        return !message.alt() && runes != null && runes.length == 1 && runes[0] == 'R';
    }

    /**
     * Passes non-key messages (cursor blink ticks) to the focused input, the
     * way a Bubble Tea parent forwards messages to its child components, and
     * returns the child's resulting command so the blink loop keeps running.
     * If the tick belonged to a previously focused cursor (focus moved), the
     * child ignores it and returns no command; restart the loop for the
     * currently focused cursor instead.
     */
    private UpdateResult<? extends Model> forwardToFocusedInput(Message message) {
        TextInput focused = focusedInput();
        if (focused == null) {
            return UpdateResult.from(this);
        }
        try {
            Command command = focused.update(message).command();
            if (command == null) {
                command = focused.cursor().blinkCommand();
            }
            return UpdateResult.from(this, command);
        } catch (Exception error) {
            Logs.error("Focused input update failed", error);
            try {
                return UpdateResult.from(this, focused.cursor().blinkCommand());
            } catch (Exception ignored) {
                return UpdateResult.from(this);
            }
        }
    }

    private TextInput focusedInput() {
        if (user == null) {
            return authScreen.focused();
        }
        if (forms.kind() != FormKind.NONE && !forms.fields().isEmpty()) {
            return forms.focus() >= 0 && forms.focus() < forms.fields().size() ? forms.fields().get(forms.focus()) : null;
        }
        return queryFocused ? queryInput : null;
    }



    private UpdateResult<? extends Model> updateApplication(KeyPressMessage message, String key) {
        if (pendingAction != PendingAction.NONE) {
            // Enter may confirm discarding a form, but never a deletion:
            // the prompt advertises only y/n for destructive actions.
            if ("y".equalsIgnoreCase(key)
                    || ("enter".equals(key) && pendingAction == PendingAction.DISCARD_FORM)) {
                PendingAction action = pendingAction;
                pendingAction = PendingAction.NONE;
                if (action == PendingAction.DISCARD_FORM) {
                    String shortcut = pendingShortcut;
                    pendingShortcut = null;
                    runAltShortcut(shortcut);
                } else {
                    try {
                        if (action == PendingAction.DELETE_PATIENT) deleteSelectedPatient();
                        else if (action == PendingAction.DELETE_SHELF) deleteSelectedShelf();
                        else deleteSelectedFolder();
                    } catch (Exception e) {
                        showError(e.getMessage());
                        Logs.error("Confirmed deletion failed", e);
                    }
                }
                return UpdateResult.from(this);
            }
            if ("n".equalsIgnoreCase(key) || "esc".equals(key)) {
                boolean discard = pendingAction == PendingAction.DISCARD_FORM;
                pendingAction = PendingAction.NONE;
                pendingShortcut = null;
                showSuccess(discard ? "Form kept." : "Deletion canceled.");
                return UpdateResult.from(this);
            }
            if (!isAltShortcut(key)) {
                return UpdateResult.from(this);
            }
            // An Alt shortcut cancels the prompt and falls through to be handled.
            boolean discard = pendingAction == PendingAction.DISCARD_FORM;
            pendingAction = PendingAction.NONE;
            pendingShortcut = null;
            showSuccess(discard ? "Form kept." : "Deletion canceled.");
        }
        if (isAltShortcut(key)) {
            if (!altAllowed(key)) {
                // Not registered for this role: swallow the key entirely
                // (no discard prompt, no error) — as if it did not exist.
                return UpdateResult.from(this);
            }
            if (forms.kind() != FormKind.NONE && isFormDirty()) {
                pendingAction = PendingAction.DISCARD_FORM;
                pendingShortcut = key;
                notice = "Discard form changes? Press y to discard and continue, n to stay.";
                noticeStyle = TuiStyles.WARN_STYLE;
                return UpdateResult.from(this);
            }
            runAltShortcut(key);
            return UpdateResult.from(this);
        }
        if (overlay != Overlay.NONE && forms.kind() == FormKind.NONE) {
            return updateOverlay(message, key);
        }
        if ("up".equals(key) && contentZone && forms.kind() != FormKind.NONE) {
            // focusField wraps, so Up from the first field goes to the last
            // instead of exiting the content zone and stranding the form.
            focusField(forms.focus() - 1);
            return UpdateResult.from(this);
        }
        if ("down".equals(key) && contentZone && forms.kind() != FormKind.NONE) {
            focusField(forms.focus() + 1);
            return UpdateResult.from(this);
        }
        if ("up".equals(key) && contentZone && forms.kind() == FormKind.NONE && tableFocused) {
            if (tableCursor > 0) {
                moveTable(-1);
                return UpdateResult.from(this);
            }
            tableFocused = false;
        }
        if ("up".equals(key)) {
            contentZone = false;
            blurContentInputs();
            return UpdateResult.from(this);
        }
        if ("down".equals(key) && contentZone && forms.kind() == FormKind.NONE) {
            if (currentScreenId() == ScreenId.FIND && queryFocused) {
                queryFocused = false;
                queryInput.blur();
                tableFocused = true;
                tableCursor = 0;
                if (tables.table() != null) tables.table().setCursor(0);
                return UpdateResult.from(this);
            }
            tableFocused = true;
            moveTable(1);
            return UpdateResult.from(this);
        }
        if ("down".equals(key) && !contentZone) {
            if (currentScreenId() == ScreenId.REQUESTS) {
                refreshQueueQuietly();
            }
            contentZone = true;
            focusContentInput();
            return UpdateResult.from(this);
        }
        if (!contentZone && ("left".equals(key) || "h".equals(key))) {
            setScreen(Math.max(0, screen - 1), false);
            return UpdateResult.from(this);
        }
        if (!contentZone && ("right".equals(key) || "l".equals(key))) {
            setScreen(Math.min(visibleScreens().size() - 1, screen + 1), false);
            return UpdateResult.from(this);
        }
        if (contentZone && forms.kind() != FormKind.NONE) {
            return updateForm(message, key);
        }
        if (contentZone && currentScreenId() == ScreenId.FIND && queryFocused) {
            if ("esc".equals(key)) { contentZone = false; blurContentInputs(); return UpdateResult.from(this); }
            if ("enter".equals(key)) { queryFocused = false; tableFocused = true; queryInput.blur(); return UpdateResult.from(this); }
            Command command;
            try {
                command = queryInput.update(message).command();
            } catch (Exception error) {
                showError(error.getMessage());
                Logs.error("Search input update failed", error);
                return UpdateResult.from(this);
            }
            tableCursor = 0;
            return UpdateResult.from(this, command);
        }
        // Plain q opens the request queue here (menu/content zones only:
        // form fields above and the search box capture q as typed text).
        if ("q".equals(key)) { openRequests(); return UpdateResult.from(this); }
        Integer directScreen = menuIndex(key);
        if (directScreen != null) { setScreen(directScreen, true); return UpdateResult.from(this); }
        if ("esc".equals(key)) { contentZone = false; tableFocused = false; blurContentInputs(); return UpdateResult.from(this); }
        if ("k".equals(key)) {
            moveTable(-1);
            return UpdateResult.from(this);
        }
        if ("j".equals(key)) {
            moveTable(1);
            return UpdateResult.from(this);
        }
        if (!contentZone && forms.kind() != FormKind.NONE && "enter".equals(key)) {
            // Enter on a hovered folder form enters its fields.
            contentZone = true;
            focusContentInput();
            return UpdateResult.from(this);
        }
        handleScreenKey(key);
        return UpdateResult.from(this);
    }

    private static boolean isAltShortcut(String key) {
        return List.of("alt+n", "alt+s", "alt+p", "alt+m", "alt+i", "alt+q", "alt+a", "alt+y").contains(key);
    }

    private boolean isFormDirty() {
        return forms.isDirty();
    }

    /** Runs an Alt shortcut, containing failures as an error notice instead of escaping update(). */
    private void runAltShortcut(String key) {
        try {
            handleAltShortcut(key);
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Alt shortcut failed", error);
        }
    }

    /** Alt shortcuts registered for the signed-in role (Phase 2); others do not exist. */
    private boolean altAllowed(String key) {
        return switch (key) {
            case "alt+n", "alt+s" -> Capability.MANAGE_FOLDERS.allows(user);
            case "alt+p" -> Capability.OPERATIONAL_POLICIES.allows(user);
            case "alt+m" -> Capability.HANDLE_MISSING.allows(user);
            case "alt+a" -> Capability.ARCHIVE.allows(user);
            case "alt+y" -> syncProvider != null && Capability.VIEW_SYNC_STATUS.allows(user);
            default -> true; // alt+i inbox, alt+q logout: every signed-in role
        };
    }

    private void handleAltShortcut(String key) {
        if ("alt+n".equals(key)) {
            overlay = Overlay.NONE;
            jumpToScreen(ScreenId.PATIENTS);
            try { PatientForm.start(screenContext, null); } catch (IOException e) { showError(e.getMessage()); }
        } else if ("alt+s".equals(key)) {
            overlay = Overlay.NONE;
            jumpToScreen(ScreenId.SHELVES);
            ShelfForm.start(screenContext, null);
        } else if ("alt+p".equals(key)) {
            overlay = Overlay.NONE;
            PolicyForm.open(screenContext);
        } else if ("alt+m".equals(key)) {
            openMissingDashboard();
        } else if ("alt+i".equals(key)) {
            openInbox();
        } else if ("alt+q".equals(key)) {
            logout();
        } else if ("alt+a".equals(key)) {
            openCandidates();
        } else if ("alt+y".equals(key)) {
            jumpToScreen(ScreenId.SYNC);
        }
    }

    private UpdateResult<? extends Model> updateForm(KeyPressMessage message, String key) {
        if (forms.fields().isEmpty()) {
            clearForm();
            return UpdateResult.from(this);
        }
        if ("esc".equals(key)) {
            FormKind previous = forms.kind();
            if (previous == FormKind.CHECKOUT || previous == FormKind.RETURN || previous == FormKind.TRANSFER) {
                exitFolderForm();
            } else {
                clearForm();
                if (previous == FormKind.REQUEST || previous == FormKind.RELEASE) {
                    focusOverlayTable();
                }
            }
            return UpdateResult.from(this);
        }
        if ("tab".equals(key) || "shift+tab".equals(key)) {
            focusField(forms.focus() + ("shift+tab".equals(key) ? -1 : 1));
            return UpdateResult.from(this);
        }
        if ("enter".equals(key)) {
            if (forms.focus() < forms.fields().size() - 1) {
                focusField(forms.focus() + 1);
            } else {
                submitForm();
            }
            return UpdateResult.from(this);
        }
        try {
            return UpdateResult.from(this, forms.fields().get(forms.focus()).update(message).command());
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Form input update failed", error);
            return UpdateResult.from(this);
        }
    }

    private void handleScreenKey(String key) {
        try {
            switch (currentScreenId()) {
                case FIND -> FindScreen.handleKey(screenContext, key);
                case SHELVES -> ShelvesScreen.handleKey(screenContext, key);
                case ARCHIVE -> ArchiveScreen.handleKey(screenContext, key);
                case REQUESTS -> RequestsScreen.handleKey(screenContext, key);
                case LOGS -> LogsScreen.handleKey(screenContext, key);
                case PATIENTS -> PatientsScreen.handleKey(screenContext, key);
                case EMPLOYEES -> EmployeesScreen.handleKey(screenContext, key);
                case SYNC -> SyncScreen.handleKey(screenContext, key);
                default -> {
                }
            }
        } catch (Exception e) {
            showError(e.getMessage());
            Logs.error("TUI action failed", e);
        }
    }

    private UpdateResult<? extends Model> updateOverlay(KeyPressMessage message, String key) {
        if ("q".equals(key)) { openRequests(); return UpdateResult.from(this); }
        if ("esc".equals(key)) {
            closeOverlay();
            return UpdateResult.from(this);
        }
        if (overlay == Overlay.MISSING
                && ("left".equals(key) || "right".equals(key) || "tab".equals(key))) {
            missingTab = 1 - missingTab;
            tableCursor = 0;
            if (tables.table() != null) tables.table().setCursor(0);
            return UpdateResult.from(this);
        }
        if ("up".equals(key)) {
            moveTable(-1);
            return UpdateResult.from(this);
        }
        if ("down".equals(key)) {
            moveTable(1);
            return UpdateResult.from(this);
        }
        try {
            if (overlay == Overlay.MISSING) MissingScreen.handleKey(screenContext, key);
            else if (overlay == Overlay.REQUESTS) RequestsScreen.handleKey(screenContext, key);
            else if (overlay == Overlay.CANDIDATES) CandidatesScreen.handleKey(screenContext, key);
            else InboxScreen.handleKey(screenContext, key);
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Overlay action failed", error);
        }
        return UpdateResult.from(this);
    }

    private void openMissingDashboard() {
        if (!Capability.HANDLE_MISSING.allows(user)) return;
        try {
            missing.applyLifecycle();
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Missing lifecycle refresh failed", error);
        }
        clearForm();
        overlay = Overlay.MISSING;
        missingTab = 0;
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
    }

    private void openInbox() {
        clearForm();
        overlay = Overlay.INBOX;
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
    }

    private void refreshQueueQuietly() {
        try {
            requests.refresh();
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Request queue refresh failed", error);
        }
    }

    private void openRequests() {
        refreshQueueQuietly();
        clearForm();
        overlay = Overlay.REQUESTS;
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
    }

    private void openCandidates() {
        if (!Capability.ARCHIVE.allows(user)) return;
        try {
            requests.refresh();
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Archive candidate refresh failed", error);
        }
        clearForm();
        overlay = Overlay.CANDIDATES;
        candidateSelection.clear();
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
    }







    private List<FolderRecord> candidateRows() throws IOException {
        return archive.candidates();
    }

















    /** Returns keyboard focus to the overlay table after an overlay form closes. */
    void focusOverlayTable() {
        if (overlay == Overlay.NONE) return;
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
        if (tables.table() != null) tables.table().setCursor(0);
    }

    /** Returns to the sign-in screen instead of exiting the program. */
    void logout() {
        user = null;
        overlay = Overlay.NONE;
        pendingAction = PendingAction.NONE;
        pendingShortcut = null;
        clearForm();
        setupAuth(AuthScreen.AuthView.LOGIN);
        screen = 0;
        contentZone = false;
        queryFocused = false;
        tableFocused = false;
        queryInput.setValue("");
        queryInput.blur();
    }

    private void closeOverlay() {
        overlay = Overlay.NONE;
        contentZone = false;
        tableFocused = false;
        tableCursor = 0;
        blurContentInputs();
    }















    void finishLogin(Employee employee) {
        user = employee;
        screen = 0;
        overlay = Overlay.NONE;
        contentZone = false;
        queryFocused = false;
        tableFocused = false;
        queryInput.blur();
        clearNotice();
    }



    private void submitForm() {
        try {
            String[] values = values(forms.fields());
            switch (forms.kind()) {
                case PATIENT -> PatientForm.submit(screenContext, values);
                case SHELF -> ShelfForm.submit(screenContext, values);
                case CHECKOUT, RETURN, TRANSFER -> CirculationScreen.submit(screenContext, values);
                case EMPLOYEE -> EmployeeForm.submit(screenContext, values);
                case POLICY -> PolicyForm.submit(screenContext, values);
                case REQUEST -> RequestForm.submit(screenContext, values);
                case RELEASE -> ReleaseForm.submit(screenContext, values);
                default -> {
                }
            }
        } catch (Exception e) {
            showError(e.getMessage());
            Logs.error("Form submission failed", e);
        }
    }











    void printSelectedLabel() throws IOException {
        FolderRecord folder = currentScreenId() == ScreenId.ARCHIVE
                ? selectedArchive() : selectedFolderForFind();
        if (folder == null) {
            showError("Select a folder first.");
            return;
        }
        var label = barcodes.exportLabel(folder);
        showSuccess("Label for " + folder.folderNumber() + " saved to " + label + ".");
    }

    void startFromSelected(FormKind kind) throws IOException {
        FolderRecord folder = selectedFolderForFind();
        if (folder == null) {
            showError("Select a folder first.");
            return;
        }
        screen = switch (kind) {
            case CHECKOUT -> screenIndex(ScreenId.CHECKOUT);
            case RETURN -> screenIndex(ScreenId.RETURN);
            case TRANSFER -> screenIndex(ScreenId.TRANSFER);
            default -> screen;
        };
        startFolderForm(kind, folder);
        contentZone = true;
    }

    private void startFolderForm(FormKind kind, FolderRecord folder) {
        CirculationScreen.startForm(screenContext, kind, folder);
    }















    void createFields(List<String> labels, List<String> placeholders, List<String> values) {
        queryFocused = false;
        queryInput.blur();
        tableFocused = false;
        forms.open(forms.kind(), labels, placeholders, values, width);
    }

    void clearForm() {
        forms.clear();
        pendingShortcut = null;
        tableCursor = 0;
        queryFocused = currentScreenId() == ScreenId.FIND;
        tableFocused = contentZone && currentScreenId() != ScreenId.FIND;
        if (queryFocused) queryInput.focus(); else queryInput.blur();
    }

    void enterContent() {
        contentZone = true;
    }

    void exitFolderForm() {
        clearForm();
        screen = 0;
        contentZone = true;
        queryFocused = true;
        tableFocused = false;
        queryInput.focus();
    }

    private void setupAuth(AuthScreen.AuthView next) {
        authScreen.show(next, width);
        notice = "";
    }

    private TextInput makeInput(String placeholder) {
        return FormEngine.newInput(placeholder, width);
    }

    private void setupQueryInput() {
        queryInput = makeInput("folder/barcode, patient, shelf, holder, runner");
        queryInput.setPrompt("Search › ");
        queryInput.setCharLimit(120);
        queryInput.blur();
    }

    private void blurContentInputs() {
        queryFocused = false;
        tableFocused = false;
        if (queryInput != null) queryInput.blur();
        // Clear the focused-field styling too, not just the widget focus, so a
        // field does not stay highlighted after returning to the menu.
        for (TextInput field : forms.fields()) {
            field.blur();
            field.setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
            field.setTextStyle(TuiStyles.NORMAL.copy());
        }
    }

    private void focusContentInput() {
        if (forms.kind() != FormKind.NONE && !forms.fields().isEmpty()) {
            focusField(forms.focus());
        } else if (currentScreenId() == ScreenId.FIND) {
            queryFocused = true;
            tableFocused = false;
            queryInput.focus();
        } else if (forms.kind() == FormKind.NONE) {
            tableFocused = true;
        }
    }



    private void focusField(int index) {
        forms.focusField(index);
    }

    private void setScreen(int next, boolean enterContent) {
        overlay = Overlay.NONE;
        screen = Math.max(0, Math.min(visibleScreens().size() - 1, next));
        if (currentScreenId() == ScreenId.REQUESTS && enterContent) {
            // Entering the menu-item queue refreshes like the q overlay
            // does, so expired holds/promotions are never shown stale.
            // Merely hovering the menu item (enterContent=false) must not
            // refresh: that would expire holds and send notifications from
            // mere menu navigation.
            refreshQueueQuietly();
        }
        contentZone = enterContent;
        tableCursor = 0;
        clearForm();
        if (currentScreenId() == ScreenId.CHECKOUT) startFolderForm(FormKind.CHECKOUT, null);
        if (currentScreenId() == ScreenId.RETURN) startFolderForm(FormKind.RETURN, null);
        if (currentScreenId() == ScreenId.TRANSFER) startFolderForm(FormKind.TRANSFER, null);
        queryFocused = currentScreenId() == ScreenId.FIND && contentZone;
        tableFocused = contentZone && currentScreenId() != ScreenId.FIND && forms.kind() == FormKind.NONE;
        if (queryFocused) queryInput.focus(); else queryInput.blur();
        if (!contentZone) blurContentInputs();
    }

    private void moveTable(int delta) {
        try {
            int size = currentRows().size();
            if (size == 0) return;
            tableCursor = Math.max(0, Math.min(size - 1, tableCursor + delta));
            if (tables.table() != null) tables.table().setCursor(tableCursor);
        } catch (Exception e) {
            showError(e.getMessage());
            Logs.error("Table navigation failed", e);
        }
    }

    private Integer menuIndex(String key) {
        if (key.length() == 1 && Character.isDigit(key.charAt(0))) {
            int digit = Integer.parseInt(key);
            int visibleCount = visibleScreens().size();
            if (digit == 0) return visibleCount > 9 ? 9 : null;
            if (digit >= 1 && digit <= visibleCount) return digit - 1;
        }
        if ("y".equals(key)) {
            List<ScreenDef> visible = visibleScreens();
            for (int i = 0; i < visible.size(); i++) {
                if (visible.get(i).id() == ScreenId.SYNC) {
                    return i;
                }
            }
        }
        return null;
    }

    private List<?> currentRows() throws IOException {
        return tables.currentRows();
    }

    void refreshTable() throws IOException {
        tables.refreshTable();
    }









    private void resizeTable() {
        if (tables.table() != null) {
            tables.table().setWidth(Math.max(1, width - TuiStyles.panel(false).getHorizontalFrameSize()));
            tables.table().setHeight(tableHeight());
        }
        for (TextInput input : forms.fields()) input.setWidth(Math.min(44, Math.max(24, width / 3)));
        authScreen.resize(width);
        if (queryInput != null) queryInput.setWidth(Math.min(44, Math.max(24, width / 3)));
    }

    String queryView() {
        return queryInput.view();
    }

    void enterFindQuery() {
        contentZone = true;
        queryFocused = true;
        tableFocused = false;
        queryInput.focus();
    }

    List<FolderRecord> findFolders() throws IOException {
        return tables.findFolders();
    }



























    private String screenBody() throws IOException {
        String body;
        if (forms.kind() != FormKind.NONE) {
            body = formBody();
        } else if (overlay == Overlay.MISSING) {
            body = MissingScreen.view(screenContext);
        } else if (overlay == Overlay.INBOX) {
            body = InboxScreen.view(screenContext);
        } else if (overlay == Overlay.REQUESTS) {
            body = RequestsScreen.view(screenContext);
        } else if (overlay == Overlay.CANDIDATES) {
            body = CandidatesScreen.view(screenContext);
        } else {
            body = switch (currentScreenId()) {
            case FIND -> FindScreen.view(screenContext);
            case CHECKOUT, RETURN, TRANSFER -> formBody();
            case SHELVES -> ShelvesScreen.view(screenContext);
            case ARCHIVE -> ArchiveScreen.view(screenContext);
            case REQUESTS -> RequestsScreen.view(screenContext);
            case LOGS -> LogsScreen.view(screenContext);
            case PATIENTS -> PatientsScreen.view(screenContext);
            case EMPLOYEES -> EmployeesScreen.view(screenContext);
            case SYNC -> SyncScreen.view(screenContext);
            };
        }
        if (pendingAction != PendingAction.NONE) {
            String prompt;
            if (pendingAction == PendingAction.DISCARD_FORM) {
                prompt = "Discard form changes? Press y to discard and continue, n to stay.";
            } else {
                String subject = switch (pendingAction) {
                    case DELETE_PATIENT -> "patient";
                    case DELETE_SHELF -> "shelf";
                    case DELETE_FOLDER -> "folder";
                    default -> "record";
                };
                prompt = "Delete this " + subject + "? This cannot be undone.  y confirm  n cancel";
            }
            body += "\n\n" + TuiStyles.WARN_STYLE.copy().bold(true).render(prompt);
        }
        return body;
    }

    String tableView() {
        return tables.tableView();
    }





























    private String formBody() {
        return forms.render();
    }



    String folderDetails(FolderRecord folder) throws IOException {
        return tables.folderDetails(folder);
    }

    private String panel(String title, String body, boolean focused, int panelWidth) {
        Style style = TuiStyles.panel(focused);
        return renderFullWidth(style, TuiStyles.HEADING.render(title.toUpperCase(Locale.ROOT)) + "\n" + body, panelWidth);
    }

    int tableHeight() {
        // Compact passes (see view()) already saved the chrome lines, so a
        // header plus one data row fits; the ultra stage drops to header only.
        if (ultraLayout) {
            return Math.max(1, 1 + extraTableRows);
        }
        if (compactLayout) {
            return Math.max(1, 2 + extraTableRows);
        }
        // Leave room for the persistent header, metric cards, navigation and footer.
        // extraTableRows is set briefly by view() for a second measuring pass.
        int chrome = height >= 34 ? 32 : 29;
        return Math.max(1, height - chrome + extraTableRows);
    }

    private String header() {
        Style style = TuiStyles.panel(false);
        int innerWidth = Math.max(1, width - style.getHorizontalFrameSize());
        String node = "node " + config.nodeId;
        String subtitle = "LOCATION AND ORGANIZATION OF CLINICAL ARCHIVES AND RECORDS INDEXING SYSTEM";
        // Keep spare columns for Lipgloss padding/border accounting so a long node name
        // cannot wrap the final word onto another line.
        int rightReserve = style.getHorizontalFrameSize();
        String line1 = TuiStyles.TITLE.render("LOCARIS")
                + " ".repeat(Math.max(1, innerWidth - visibleWidth("LOCARIS") - visibleWidth(node) - rightReserve))
                + TuiStyles.LABEL.render("node ") + TuiStyles.NORMAL.render(config.nodeId);
        String line2 = TuiStyles.SUBTITLE.render(fitRight(subtitle, innerWidth));
        String content = line1 + "\n" + line2;
        // Own profile (Phase 4): role · name · department · verification,
        // only where the terminal has spare rows (tall layouts).
        if (height >= 34 && user != null) {
            String profile = Roles.normalize(user.role()) + " · " + user.displayName()
                    + (user.department().isBlank() ? "" : " · " + user.department())
                    + (Roles.requiresVerification(user.role())
                            ? user.verified() ? " · verified" : " · pending verification" : "");
            content += "\n" + TuiStyles.LABEL.render(profile);
        }
        return renderFullWidth(style, content, width);
    }

    /** Per-role dashboard cards (§5.3); counts come from the scoped {@code statsFor}. */
    private String statsCards() throws IOException {
        return dashboardCards.render(user, width, height);
    }





    private String menuBar() {
        return MenuBarRenderer.render(visibleScreens(), screen, contentZone, width, compactLayout);
    }

    private String footer() {
        boolean showSync = syncProvider != null
                && Capability.VIEW_SYNC_STATUS.allows(user);
        return FooterBar.render(user, notice, noticeStyle, compactLayout, width, showSync);
    }

    @Override
    public String view() {
        if (user == null) {
            try {
                return authScreen.view(screenContext);
            } catch (Exception error) {
                Logs.error("Unable to render sign-in screen", error);
                return "LOCARIS\n\nUnable to render the sign-in screen: " + error.getMessage();
            }
        }
        tables.clearRenderCaches();
        try {
            String title;
            if (overlay == Overlay.MISSING) {
                title = missingTab == 0 ? "Missing · awaiting confirmation" : "Missing · missing";
            } else if (overlay == Overlay.INBOX) {
                title = "Notification inbox";
            } else if (overlay == Overlay.REQUESTS) {
                title = "Request queue";
            } else if (overlay == Overlay.CANDIDATES) {
                title = "Archive candidates";
            } else {
                title = forms.kind() == FormKind.NONE
                        ? visibleScreens().get(Math.max(0, Math.min(visibleScreens().size() - 1, screen))).label()
                        : forms.title();
            }
            String body = renderBodyOnce();
            String chrome = header() + "\n\n" + statsCards() + "\n\n" + menuBar() + "\n\n";
            String content = panel(title, body, contentZone, width);
            String top = chrome + content;
            String footer = footer();
            int footerLines = footer.split("\\R", -1).length;
            int rawFiller = height - top.split("\\R", -1).length - footerLines - 1;
            int fillerRows = Math.max(0, rawFiller);
            if (fillerRows > 0 && forms.kind() == FormKind.NONE && tables.tableBuiltThisPass()) {
                // Grow the table into the leftover rows first, so the space
                // shows more records instead of sitting blank.
                String grownBody;
                extraTableRows = fillerRows;
                try {
                    grownBody = renderBodyOnce();
                } finally {
                    extraTableRows = 0;
                }
                String grownContent = panel(title, grownBody, contentZone, width);
                int remaining = height - (chrome + grownContent).split("\\R", -1).length
                        - footerLines - 1;
                if (remaining >= 0) {
                    if (remaining > 0) {
                        grownContent = panel(title, grownBody + "\n".repeat(remaining),
                                contentZone, width);
                    }
                    return chrome + grownContent + "\n\n" + footer;
                }
                // Growing overshot the terminal height; fall through to padding.
            }
            if (fillerRows > 0) {
                // No table to grow (or it could not absorb the space):
                // stretch the content panel to the footer instead of leaving
                // blank rows between panels.
                String stretched = panel(title, body + "\n".repeat(fillerRows), contentZone, width);
                return chrome + stretched + "\n\n" + footer;
            }
            if (rawFiller < 0) {
                // The normal layout exceeds the terminal height (narrow
                // terminals wrap the menu/footer onto more lines than the
                // fixed chrome budget assumed, and long forms never used
                // that budget at all): re-render one compact pass instead
                // of clipping the footer/notices off the bottom.
                return renderCompact(title);
            }
            return top + "\n\n" + footer;
        } catch (Exception e) {
            Logs.error("Unable to render TUI", e);
            try {
                return header() + "\n\n" + TuiStyles.CRIT_STYLE.render("Unable to render the current screen: " + e.getMessage())
                        + "\n\n" + footer();
            } catch (Exception ignored) {
                return "LOCARIS\n\nUnable to render the current screen: " + e.getMessage();
            }
        }
    }

    /**
     * Compact re-render used only when the normal layout overflows the
     * terminal height: stats cards are omitted, the menu collapses to one
     * truncated line, the footer to one line, blank spacer lines in the
     * body are trimmed, and tables shrink to header+one row. If that
     * still overflows, an ultra stage also drops the blank separator
     * lines between panels and shrinks tables to the header row. The
     * content panel is then padded so the result fills the height
     * exactly. Normal (fitting) sizes never take this path, so their
     * exact-fill layouts are unchanged.
     */
    private String renderCompact(String title) throws IOException {
        compactLayout = true;
        try {
            String body = renderBodyOnce();
            String chrome = header() + "\n\n" + menuBar() + "\n\n";
            String content = panel(title, body, contentZone, width);
            String foot = footer();
            int pad = height - lineCount(chrome + content + "\n\n" + foot);
            if (pad >= 0) {
                if (pad > 0) {
                    content = panel(title, body + "\n".repeat(pad), contentZone, width);
                }
                return chrome + content + "\n\n" + foot;
            }
            ultraLayout = true;
            String ultraBody = renderBodyOnce();
            String ultraChrome = header() + "\n" + menuBar() + "\n";
            String ultraContent = panel(title, ultraBody, contentZone, width);
            String ultraFoot = footer();
            int ultraPad = height - lineCount(ultraChrome + ultraContent + "\n" + ultraFoot);
            if (ultraPad >= 0) {
                if (ultraPad > 0) {
                    ultraContent = panel(title, ultraBody + "\n".repeat(ultraPad), contentZone, width);
                }
                return ultraChrome + ultraContent + "\n" + ultraFoot;
            }
            // Absurdly small terminal: drop body lines from the bottom
            // (hints first, then trailing rows/fields) until it fits.
            List<String> bodyLines = new ArrayList<>(List.of(ultraBody.split("\n", -1)));
            while (!bodyLines.isEmpty()) {
                String candidateBody = String.join("\n", bodyLines);
                String candidateContent = panel(title, candidateBody, contentZone, width);
                String candidate = ultraChrome + candidateContent + "\n" + ultraFoot;
                int candidatePad = height - lineCount(candidate);
                if (candidatePad >= 0) {
                    if (candidatePad > 0) {
                        candidateContent = panel(title, candidateBody + "\n".repeat(candidatePad),
                                contentZone, width);
                        candidate = ultraChrome + candidateContent + "\n" + ultraFoot;
                    }
                    return candidate;
                }
                bodyLines.remove(bodyLines.size() - 1);
            }
            String joined = ultraChrome + ultraContent + "\n" + ultraFoot;
            String[] joinedLines = joined.split("\\R", -1);
            return String.join("\n", List.of(joinedLines).subList(0, Math.min(height, joinedLines.length)));
        } finally {
            compactLayout = false;
            ultraLayout = false;
        }
    }

    private static int lineCount(String text) {
        return text.split("\\R", -1).length;
    }

    /** Renders the content body once, recording whether a table was built. */
    private String renderBodyOnce() throws IOException {
        tables.beginPass();
        String body = screenBody();
        if (compactLayout) {
            // Trim blank spacer lines between body sections.
            body = body.replaceAll("\\n\\n+", "\n");
        }
        return body;
    }



    FolderRecord selectedFolderForFind() throws IOException {
        List<FolderRecord> rows = findFolders();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    private Patient selectedPatient() throws IOException {
        List<Patient> rows = patients.list();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    private Employee selectedEmployee() throws IOException {
        List<Employee> rows = employees.list();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    void toggleSelectedEmployee() throws IOException {
        if (!Roles.canManageEmployees(user)) {
            showError("Administrator access is required to manage employee accounts.");
            return;
        }
        Employee employee = selectedEmployee();
        if (employee == null) {
            showError("Select an employee first.");
            return;
        }
        Employee updated = employees.setActive(user, employee.id(), !employee.active());
        showSuccess(updated.username() + (updated.active() ? " activated." : " deactivated."));
    }

    private Shelf selectedShelf() throws IOException {
        List<ShelfService.ShelfView> rows = shelves.views();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1)).shelf();
    }

    private FolderRecord selectedArchive() throws IOException {
        List<FolderRecord> rows = archive.list().stream().filter(FolderRecord::archived).toList();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    void toggleArchiveSelected() throws IOException {
        FolderRecord folder = selectedFolderForFind();
        if (folder == null) return;
        if (folder.archived()) restoreSelected(folder); else archiveSelected(folder);
    }

    private void archiveSelected(FolderRecord folder) throws IOException {
        if (folder == null) { showError("Select a folder first."); return; }
        FolderRecord result = archive.archive(folder, user.username());
        circulation.archiveEvent(folder, result, user.username());
        showSuccess(result.folderNumber() + " archived. It remains searchable and is marked *.");
    }

    void restoreSelected() throws IOException { restoreSelected(selectedArchive()); }

    private void restoreSelected(FolderRecord folder) throws IOException {
        if (folder == null) { showError("Select an archived folder first."); return; }
        FolderRecord result = archive.restore(folder, user.username());
        circulation.restoreEvent(folder, result, user.username());
        tableCursor = 0;
        showSuccess(folder.folderNumber() + " restored to shelf " + folder.shelfCode() + ".");
    }

    void markMissingSelected() throws IOException {
        FolderRecord folder = selectedFolderForFind();
        if (folder == null) {
            showError("Select a folder first.");
            return;
        }
        // Same guarded, notifying path as the missing dashboard.
        missing.markMissing(user, folder.folderNumber());
        tableCursor = 0;
        showSuccess(folder.folderNumber() + " marked missing.");
    }

    private void deleteSelectedPatient() throws IOException {
        Patient patient = selectedPatient();
        if (patient == null) return;
        patients.delete(patient.id(), user.username());
        tableCursor = 0;
        showSuccess("Patient " + patient.patientNumber() + " deleted.");
    }

    private void deleteSelectedFolder() throws IOException {
        FolderRecord folder = selectedFolderForFind();
        if (folder == null) return;
        archive.delete(folder.id(), user.username());
        tableCursor = 0;
        showSuccess("Folder " + folder.folderNumber() + " deleted.");
    }

    void requestDeleteFolder() throws IOException {
        if (selectedFolderForFind() == null) { showError("Select a folder first."); return; }
        pendingAction = PendingAction.DELETE_FOLDER;
        notice = "Press y to delete the selected folder or n to cancel.";
        noticeStyle = TuiStyles.WARN_STYLE;
    }

    void requestDeletePatient() throws IOException {
        if (selectedPatient() == null) { showError("Select a patient first."); return; }
        pendingAction = PendingAction.DELETE_PATIENT;
        notice = "Press y to delete the selected patient or n to cancel.";
        noticeStyle = TuiStyles.WARN_STYLE;
    }

    private void deleteSelectedShelf() throws IOException {
        Shelf shelf = selectedShelf();
        if (shelf == null) return;
        shelves.delete(shelf.id(), user.username());
        tableCursor = 0;
        showSuccess("Shelf " + shelf.code() + " deleted.");
    }

    void requestDeleteShelf() throws IOException {
        if (selectedShelf() == null) { showError("Select a shelf first."); return; }
        pendingAction = PendingAction.DELETE_SHELF;
        notice = "Press y to delete the selected shelf or n to cancel.";
        noticeStyle = TuiStyles.WARN_STYLE;
    }













    private static String[] values(TextInput[] inputs) {
        String[] result = new String[inputs.length];
        for (int i = 0; i < inputs.length; i++) result[i] = inputs[i].value().trim();
        return result;
    }

    private static String[] values(List<TextInput> inputs) {
        String[] result = new String[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) result[i] = inputs.get(i).value().trim();
        return result;
    }

    private static int wrap(int value, int size) {
        return (value % size + size) % size;
    }





    void showSuccess(String message) {
        notice = message == null ? "" : message;
        noticeStyle = TuiStyles.OK_STYLE;
    }

    void showError(String message) {
        notice = message == null || message.isBlank() ? "Operation failed." : message;
        noticeStyle = TuiStyles.CRIT_STYLE;
    }

    void clearNotice() {
        notice = "";
        noticeStyle = TuiStyles.HELP;
    }
}
