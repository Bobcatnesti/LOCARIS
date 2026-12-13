package com.locaris.tui;

import com.locaris.Config;
import com.locaris.identity.Capability;
import com.locaris.identity.Roles;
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
    /** Menu screens in display order; per-role visibility is {@link #visibleScreens()}. */
    private enum ScreenId { FIND, CHECKOUT, RETURN, TRANSFER, REQUESTS, SHELVES, ARCHIVE, LOGS, PATIENTS, EMPLOYEES }

    private record ScreenDef(ScreenId id, String label) {
    }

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
            new ScreenDef(ScreenId.EMPLOYEES, "Employees"));

    private enum AuthView { LOGIN, REGISTER, RECOVER }
    private enum FormKind { NONE, PATIENT, SHELF, CHECKOUT, RETURN, TRANSFER, EMPLOYEE, POLICY, REQUEST, RELEASE }
    private enum Overlay { NONE, MISSING, INBOX, REQUESTS, CANDIDATES }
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

    private AuthView authView = AuthView.LOGIN;
    private TextInput[] authInputs = new TextInput[0];
    private int authFocus;
    private Employee user;

    private int width = 120;
    private int height = 34;
    private int screen;
    private boolean contentZone;
    private boolean queryFocused;
    private boolean tableFocused;
    private TextInput queryInput;
    private List<TextInput> fields = new ArrayList<>();
    private List<String> fieldLabels = new ArrayList<>();
    private int fieldFocus;
    private FormKind formKind = FormKind.NONE;
    private PendingAction pendingAction = PendingAction.NONE;
    private String pendingShortcut;
    private List<String> fieldInitialValues = new ArrayList<>();
    private String editingId = "";
    private int tableCursor;
    private Table table;
    private String notice = "";
    private Style noticeStyle = TuiStyles.HELP;
    private Overlay overlay = Overlay.NONE;
    private int missingTab;
    private boolean startupKeySeen;
    private final Set<String> candidateSelection = new LinkedHashSet<>();
    private int extraTableRows;
    private boolean tableBuiltThisPass;
    private Map<String, String> patientNamesCache;
    private List<FolderRecord> findFoldersCache;
    private String tableCacheKey;
    private List<Column> tableCacheColumns;
    private List<Row> tableCacheRows;
    private List<ShelfService.CapacityStatus> shelfStatuses;
    private List<ShelfService.CapacityStatus> tableCacheShelfStatuses;
    private boolean compactLayout;
    private boolean ultraLayout;

    public LocarisTui(Config config, RecordStore storage, AuthenticationService authentication, PatientService patients,
                      ShelfService shelves, ArchiveService archive, CirculationService circulation,
                      DashboardService dashboard, EmployeeService employees, PolicyService policies,
                      NotificationService notifications, MissingService missing, RequestService requests,
                      BarcodeService barcodes) {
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
        setupAuth(AuthView.LOGIN);
        setupQueryInput();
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
                    default -> true;
                })
                .toList();
    }

    /** The screen at the current visible-menu index ({@link #screen} is that index). */
    private ScreenId currentScreenId() {
        List<ScreenDef> visible = visibleScreens();
        int index = Math.max(0, Math.min(visible.size() - 1, screen));
        return visible.get(index).id();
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

    @Override
    public Command init() {
        return Command.batch(Command.setWindowTitle("LOCARIS — Single Mode"), Cursor::blink);
    }

    @Override
    public UpdateResult<? extends Model> update(Message message) {
        clearRenderCaches();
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
                ? updateAuth(keyMessage, key)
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
            return authInputs.length == 0 ? null : authInputs[authFocus];
        }
        if (formKind != FormKind.NONE && !fields.isEmpty()) {
            return fieldFocus >= 0 && fieldFocus < fields.size() ? fields.get(fieldFocus) : null;
        }
        return queryFocused ? queryInput : null;
    }

    private UpdateResult<? extends Model> updateAuth(KeyPressMessage message, String key) {
        if ("esc".equals(key)) {
            if (authView != AuthView.LOGIN) {
                setupAuth(AuthView.LOGIN);
                return UpdateResult.from(this);
            }
            return UpdateResult.from(this, QuitMessage::new);
        }
        if ("ctrl+r".equals(key)) {
            setupAuth(AuthView.REGISTER);
            return UpdateResult.from(this);
        }
        if ("ctrl+f".equals(key)) {
            setupAuth(AuthView.RECOVER);
            return UpdateResult.from(this);
        }
        if ("ctrl+l".equals(key)) {
            setupAuth(AuthView.LOGIN);
            return UpdateResult.from(this);
        }
        if ("down".equals(key)) {
            focusAuth(authFocus + 1);
            return UpdateResult.from(this);
        }
        if ("up".equals(key)) {
            focusAuth(authFocus - 1);
            return UpdateResult.from(this);
        }
        if ("tab".equals(key) || "shift+tab".equals(key)) {
            focusAuth(authFocus + ("shift+tab".equals(key) ? -1 : 1));
            return UpdateResult.from(this);
        }
        if ("enter".equals(key)) {
            if (authFocus < authInputs.length - 1) {
                focusAuth(authFocus + 1);
                return UpdateResult.from(this);
            }
            submitAuth();
            return UpdateResult.from(this);
        }
        // Alt-modified rune keys are shortcuts, never typed text: tui4j's
        // TextInput would otherwise insert the rune (e.g. Alt+Q would
        // append 'q' to the password). Swallow only those: TextInput's own
        // Alt bindings (tui4j textinput Keys defaults) and Ctrl+Alt/AltGr
        // rune combos (key string contains "ctrl+") must reach the focused
        // input, as must non-rune Alt keys, which carry no runes.
        char[] runes = message.runes();
        Set<String> textInputAltBindings = Set.of(
                "alt+backspace", "alt+delete", "alt+d", "alt+f", "alt+b", "alt+left", "alt+right");
        if (message.alt()
                && runes != null
                && runes.length > 0
                && !key.contains("ctrl+")
                && !textInputAltBindings.contains(key)) {
            return UpdateResult.from(this);
        }
        try {
            return UpdateResult.from(this, authInputs[authFocus].update(message).command());
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Sign-in input update failed", error);
            return UpdateResult.from(this);
        }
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
            if (formKind != FormKind.NONE && isFormDirty()) {
                pendingAction = PendingAction.DISCARD_FORM;
                pendingShortcut = key;
                notice = "Discard form changes? Press y to discard and continue, n to stay.";
                noticeStyle = TuiStyles.WARN_STYLE;
                return UpdateResult.from(this);
            }
            runAltShortcut(key);
            return UpdateResult.from(this);
        }
        if (overlay != Overlay.NONE && formKind == FormKind.NONE) {
            return updateOverlay(message, key);
        }
        if ("up".equals(key) && contentZone && formKind != FormKind.NONE) {
            // focusField wraps, so Up from the first field goes to the last
            // instead of exiting the content zone and stranding the form.
            focusField(fieldFocus - 1);
            return UpdateResult.from(this);
        }
        if ("down".equals(key) && contentZone && formKind != FormKind.NONE) {
            focusField(fieldFocus + 1);
            return UpdateResult.from(this);
        }
        if ("up".equals(key) && contentZone && formKind == FormKind.NONE && tableFocused) {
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
        if ("down".equals(key) && contentZone && formKind == FormKind.NONE) {
            if (currentScreenId() == ScreenId.FIND && queryFocused) {
                queryFocused = false;
                queryInput.blur();
                tableFocused = true;
                tableCursor = 0;
                if (table != null) table.setCursor(0);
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
        if (contentZone && formKind != FormKind.NONE) {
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
        if (!contentZone && formKind != FormKind.NONE && "enter".equals(key)) {
            // Enter on a hovered folder form enters its fields.
            contentZone = true;
            focusContentInput();
            return UpdateResult.from(this);
        }
        handleScreenKey(key);
        return UpdateResult.from(this);
    }

    private static boolean isAltShortcut(String key) {
        return List.of("alt+n", "alt+s", "alt+p", "alt+m", "alt+i", "alt+q", "alt+a").contains(key);
    }

    private boolean isFormDirty() {
        if (fields.size() != fieldInitialValues.size()) {
            return false;
        }
        for (int i = 0; i < fields.size(); i++) {
            if (!fields.get(i).value().equals(fieldInitialValues.get(i))) {
                return true;
            }
        }
        return false;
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
            default -> true; // alt+i inbox, alt+q logout: every signed-in role
        };
    }

    private void handleAltShortcut(String key) {
        if ("alt+n".equals(key)) {
            overlay = Overlay.NONE;
            jumpToScreen(ScreenId.PATIENTS);
            try { startPatientForm(null); } catch (IOException e) { showError(e.getMessage()); }
        } else if ("alt+s".equals(key)) {
            overlay = Overlay.NONE;
            jumpToScreen(ScreenId.SHELVES);
            startShelfForm(null);
        } else if ("alt+p".equals(key)) {
            overlay = Overlay.NONE;
            openPolicyForm();
        } else if ("alt+m".equals(key)) {
            openMissingDashboard();
        } else if ("alt+i".equals(key)) {
            openInbox();
        } else if ("alt+q".equals(key)) {
            logout();
        } else if ("alt+a".equals(key)) {
            openCandidates();
        }
    }

    private UpdateResult<? extends Model> updateForm(KeyPressMessage message, String key) {
        if (fields.isEmpty()) {
            clearForm();
            return UpdateResult.from(this);
        }
        if ("esc".equals(key)) {
            FormKind previous = formKind;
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
            focusField(fieldFocus + ("shift+tab".equals(key) ? -1 : 1));
            return UpdateResult.from(this);
        }
        if ("enter".equals(key)) {
            if (fieldFocus < fields.size() - 1) {
                focusField(fieldFocus + 1);
            } else {
                submitForm();
            }
            return UpdateResult.from(this);
        }
        try {
            return UpdateResult.from(this, fields.get(fieldFocus).update(message).command());
        } catch (Exception error) {
            showError(error.getMessage());
            Logs.error("Form input update failed", error);
            return UpdateResult.from(this);
        }
    }

    private void handleScreenKey(String key) {
        try {
            switch (currentScreenId()) {
                case FIND -> {
                    if ("enter".equals(key)) {
                        contentZone = true;
                        queryFocused = true;
                        tableFocused = false;
                        queryInput.focus();
                    } else if ("c".equals(key) && Capability.CHECKOUT.allows(user)) {
                        startFromSelected(FormKind.CHECKOUT);
                    } else if ("r".equals(key)) {
                        startFromSelected(FormKind.RETURN);
                    } else if ("t".equals(key)) {
                        startFromSelected(FormKind.TRANSFER);
                    } else if ("a".equals(key) && Capability.ARCHIVE.allows(user)) {
                        toggleArchiveSelected();
                    } else if ("m".equals(key) && Capability.HANDLE_MISSING.allows(user)) {
                        markMissingSelected();
                    } else if ("b".equals(key)) {
                        printSelectedLabel();
                    } else if ("d".equals(key) && Capability.MANAGE_FOLDERS.allows(user)) {
                        requestDeleteFolder();
                    }
                }
                case SHELVES -> {
                    if ("a".equals(key) || "n".equals(key)) startShelfForm(null);
                    else if ("e".equals(key) || "enter".equals(key)) startShelfForm(selectedShelf());
                    else if ("d".equals(key)) requestDeleteShelf();
                }
                case ARCHIVE -> {
                    if ("r".equals(key)) restoreSelected();
                    else if ("b".equals(key)) printSelectedLabel();
                }
                case REQUESTS -> handleRequestKey(key);
                case LOGS -> {
                    if ("l".equals(key)) logout();
                }
                case PATIENTS -> {
                    if ("n".equals(key)) startPatientForm(null);
                    else if ("enter".equals(key) || "e".equals(key)) startPatientForm(selectedPatient());
                    else if ("d".equals(key)) requestDeletePatient();
                }
                case EMPLOYEES -> {
                    if ("n".equals(key)) startEmployeeForm(null);
                    else if ("enter".equals(key) || "e".equals(key)) startEmployeeForm(selectedEmployee());
                    else if ("a".equals(key)) toggleSelectedEmployee();
                }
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
            if (table != null) table.setCursor(0);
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
            if (overlay == Overlay.MISSING) handleMissingKey(key);
            else if (overlay == Overlay.REQUESTS) handleRequestKey(key);
            else if (overlay == Overlay.CANDIDATES) handleCandidateKey(key);
            else handleInboxKey(key);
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

    private void handleCandidateKey(String key) throws IOException {
        if (!Roles.canArchive(user)) {
            showError("Records Officer or Administrator access is required to review archive candidates.");
            return;
        }
        if ("space".equals(key) || " ".equals(key)) {
            FolderRecord folder = selectedCandidate();
            if (folder == null) {
                showError("There are no archive candidates.");
                return;
            }
            if (!candidateSelection.remove(folder.id())) candidateSelection.add(folder.id());
            return;
        }
        if ("a".equals(key) || "enter".equals(key)) {
            approveCandidates(false);
            return;
        }
        if ("p".equals(key)) {
            approveCandidates(true);
        }
    }

    private void approveCandidates(boolean all) throws IOException {
        List<FolderRecord> rows = candidateRows();
        List<String> ids = new ArrayList<>();
        if (all) {
            rows.forEach(folder -> ids.add(folder.id()));
        } else if (!candidateSelection.isEmpty()) {
            ids.addAll(candidateSelection);
        } else {
            FolderRecord selected = selectedCandidate();
            if (selected != null) ids.add(selected.id());
        }
        if (ids.isEmpty()) {
            showError("Select at least one archive candidate.");
            return;
        }
        var approved = archive.approveCandidates(user, ids);
        Map<String, FolderRecord> beforeById = new HashMap<>();
        rows.forEach(folder -> beforeById.put(folder.id(), folder));
        for (FolderRecord folder : approved) {
            circulation.archiveEvent(beforeById.getOrDefault(folder.id(), folder), folder, user.username());
        }
        candidateSelection.clear();
        tableCursor = 0;
        showSuccess(approved.size() + " folder" + (approved.size() == 1 ? "" : "s")
                + " approved and moved to long-term archive.");
    }

    private FolderRecord selectedCandidate() throws IOException {
        List<FolderRecord> rows = candidateRows();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    private List<FolderRecord> candidateRows() throws IOException {
        return archive.candidates();
    }

    private void handleRequestKey(String key) throws IOException {
        switch (key) {
            case "n" -> startRequestForm();
            case "f" -> fulfillSelectedRequest();
            case "c" -> cancelSelectedRequest();
            case "x" -> startReleaseForm();
            default -> {
            }
        }
    }

    private FolderRequest selectedRequest() throws IOException {
        List<FolderRequest> rows = requestRows();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    private List<FolderRequest> requestRows() throws IOException {
        return requests.queueFor(user);
    }

    private void startRequestForm() throws IOException {
        FolderRequest selected = selectedRequest();
        formKind = FormKind.REQUEST;
        editingId = "";
        createFields(
                List.of("Folder no.", "Requester username", "Priority", "Ward / department",
                        "Runner (optional)", "Reserve when returned"),
                List.of("F-00001", "blank = you", "Emergency / Urgent / Routine", "blank = requester ward",
                        "optional", "y or n"),
                List.of(selected == null ? "" : selected.folderNumber(), "", "Routine",
                        "", "", "n"));
    }

    private void submitRequest(String[] values) throws IOException {
        boolean reserve = reserveWhenReturned(values[5]);
        FolderRequest request = requests.create(user, values[0], values[1], values[2], reserve,
                values[3], values[4]);
        showSuccess("Request for " + request.folderNumber() + " is "
                + request.status().name().toLowerCase(Locale.ROOT) + ".");
        clearForm();
        focusOverlayTable();
    }

    private void fulfillSelectedRequest() throws IOException {
        FolderRequest selected = selectedRequest();
        if (selected == null) {
            showError("Select a request first.");
            return;
        }
        if (!user.id().equals(selected.requesterEmployeeId()) && !Roles.canWorkQueue(user)) {
            showError("Only the requester or a queue worker may fulfill this request.");
            return;
        }
        requests.fulfill(user, selected.id(), "");
        showSuccess("Request for " + selected.folderNumber() + " fulfilled.");
        tableCursor = 0;
    }

    private void cancelSelectedRequest() throws IOException {
        FolderRequest selected = selectedRequest();
        if (selected == null) {
            showError("Select a request first.");
            return;
        }
        if (!user.id().equals(selected.requesterEmployeeId()) && !Roles.canWorkQueue(user)) {
            showError("Only the requester or a queue worker may cancel this request.");
            return;
        }
        requests.cancel(user, selected.id(), "Cancelled from the request queue");
        showSuccess("Request for " + selected.folderNumber() + " cancelled.");
        tableCursor = 0;
    }

    private void startReleaseForm() throws IOException {
        FolderRequest selected = selectedRequest();
        if (selected == null) {
            showError("Select a request first.");
            return;
        }
        if (selected.status() != com.locaris.models.RequestStatus.RESERVED) {
            showError("Only a reserved hold can be released.");
            return;
        }
        if (!Roles.canReleaseHold(user)) {
            showError("Only Records or an administrator may release a reservation hold.");
            return;
        }
        formKind = FormKind.RELEASE;
        editingId = selected.id();
        createFields(List.of("Release reason"), List.of("required"),
                List.of(""));
    }

    private void submitRelease(String[] values) throws IOException {
        requests.release(user, editingId, values[0]);
        showSuccess("Reservation hold released.");
        clearForm();
        focusOverlayTable();
    }

    /** Returns keyboard focus to the overlay table after an overlay form closes. */
    private void focusOverlayTable() {
        if (overlay == Overlay.NONE) return;
        contentZone = true;
        queryFocused = false;
        queryInput.blur();
        tableFocused = true;
        tableCursor = 0;
        if (table != null) table.setCursor(0);
    }

    /** Returns to the sign-in screen instead of exiting the program. */
    private void logout() {
        user = null;
        overlay = Overlay.NONE;
        pendingAction = PendingAction.NONE;
        pendingShortcut = null;
        clearForm();
        setupAuth(AuthView.LOGIN);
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

    private void handleMissingKey(String key) throws IOException {
        // Tab switching must work even when the current tab is empty.
        if ("1".equals(key)) {
            missingTab = 0;
            tableCursor = 0;
            return;
        }
        if ("2".equals(key)) {
            missingTab = 1;
            tableCursor = 0;
            return;
        }
        MissingService.MissingView selected = selectedMissing();
        if (selected == null) {
            showError("Select an overdue or missing folder first.");
            return;
        }
        switch (key) {
            case "b" -> remindSelected(selected, false);
            case "r" -> remindSelected(selected, true);
            case "c" -> claimSelected(selected);
            case "f" -> {
                missing.markFound(user, selected.folder().folderNumber());
                showSuccess("Folder " + selected.folder().folderNumber() + " marked found and returned.");
                tableCursor = 0;
            }
            case "m" -> {
                missing.markMissing(user, selected.folder().folderNumber());
                showSuccess("Folder " + selected.folder().folderNumber() + " marked missing.");
                tableCursor = 0;
            }
            default -> {
            }
        }
    }

    private void remindSelected(MissingService.MissingView selected, boolean runner) throws IOException {
        Employee recipient = missing.recipientFor(selected.folder(), runner).orElse(null);
        if (recipient == null) {
            showError("No linked employee account for the " + (runner ? "runner" : "borrower")
                    + ". Choose a different folder or update the employee name.");
            return;
        }
        missing.remind(user, selected.folder().folderNumber(), recipient.id());
        showSuccess("Reminder sent to " + recipient.displayName() + ".");
    }

    private void claimSelected(MissingService.MissingView selected) throws IOException {
        Employee claimant = missing.recipientFor(selected.folder(), false).orElse(null);
        if (claimant == null) {
            showError("No linked borrower account. Record the claim from the employee's own account.");
            return;
        }
        missing.claim(user, selected.folder().folderNumber(), claimant.id());
        showSuccess("Claim recorded for " + claimant.displayName() + ".");
    }

    private void handleInboxKey(String key) throws IOException {
        if ("a".equals(key)) {
            int changed = notifications.markAllRead(user);
            showSuccess(changed + " notification" + (changed == 1 ? "" : "s") + " marked read.");
            return;
        }
        if ("enter".equals(key) || "r".equals(key)) {
            Notification selected = selectedNotification();
            if (selected == null) {
                showError("There are no notifications to read.");
                return;
            }
            notifications.markRead(user, selected.id());
            showSuccess("Notification marked read.");
        }
    }

    private MissingService.MissingView selectedMissing() throws IOException {
        List<MissingService.MissingView> rows = missingRows();
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    /** Scoped in service (D10): handlers see all, others only held/run folders. */
    private List<MissingService.MissingView> missingRows() throws IOException {
        return missing.viewsFor(user).stream()
                .filter(view -> missingTab == 0
                        ? view.folder().status() == FolderStatus.BORROWED
                                && (view.stage() == MissingService.Stage.AWAITING_CONFIRMATION
                                || view.stage() == MissingService.Stage.CLAIMED)
                        : view.folder().status() == FolderStatus.MISSING)
                .toList();
    }

    private Notification selectedNotification() throws IOException {
        List<Notification> rows = notifications.inbox(user);
        return rows.isEmpty() ? null : rows.get(Math.min(tableCursor, rows.size() - 1));
    }

    private void submitAuth() {
        try {
            String[] values = values(authInputs);
            if (authView == AuthView.LOGIN) {
                Optional<Employee> result = authentication.authenticate(values[0], values[1]);
                if (result.isEmpty()) throw new IllegalArgumentException("Invalid username or password.");
                user = result.get();
                screen = 0;
                overlay = Overlay.NONE;
                contentZone = false;
                queryFocused = false;
                tableFocused = false;
                queryInput.blur();
                clearNotice();
            } else if (authView == AuthView.REGISTER) {
                if (Roles.requiresVerification(values[2])) {
                    throw new IllegalArgumentException(
                            "Doctor and nurse accounts are created by an administrator after hospital ID verification.");
                }
                authentication.register(values[0], values[1], values[2], values[3], values[4]);
                setupAuth(AuthView.LOGIN);
                showSuccess("Account created. Pending administrator activation before sign-in.");
            } else {
                authentication.recover(values[0], values[1], values[2], values[3]);
                setupAuth(AuthView.LOGIN);
                showSuccess("Password and recovery code updated. Sign in again.");
            }
        } catch (Exception e) {
            showError(e.getMessage());
            Logs.error("Authentication action failed", e);
        }
    }

    private void submitForm() {
        try {
            String[] values = values(fields);
            switch (formKind) {
                case PATIENT -> submitPatient(values);
                case SHELF -> submitShelf(values);
                case CHECKOUT -> submitCheckout(values);
                case RETURN -> submitReturn(values);
                case TRANSFER -> submitTransfer(values);
                case EMPLOYEE -> submitEmployee(values);
                case POLICY -> submitPolicy(values);
                case REQUEST -> submitRequest(values);
                case RELEASE -> submitRelease(values);
                default -> {
                }
            }
        } catch (Exception e) {
            showError(e.getMessage());
            Logs.error("Form submission failed", e);
        }
    }

    private void submitPatient(String[] values) throws IOException {
        Patient patient;
        LocalDate dob = Validation.date(values[1], "Date of birth", false);
        if (editingId.isBlank()) {
            patient = patients.create(values[0], values[2], dob, values[3], values[4], user.username());
            try {
                archive.create(patient.id(), values[5], values[6], values[7], user.username());
            } catch (IOException | RuntimeException failure) {
                try {
                    patients.delete(patient.id(), user.username());
                } catch (IOException | RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
            showSuccess("Patient and folder " + values[5].toUpperCase(Locale.ROOT) + " added.");
        } else {
            Patient existing = patients.findById(editingId)
                    .orElseThrow(() -> new IllegalArgumentException("Patient no longer exists."));
            Validation.required(values[0], "Patient number");
            Validation.required(values[2], "Full name");
            patients.findByNumber(values[0])
                    .filter(other -> !other.id().equals(existing.id()))
                    .ifPresent(other -> { throw new IllegalArgumentException(
                            "Patient number " + values[0].toUpperCase(Locale.ROOT) + " already exists."); });
            // Mirror PatientService.requireValidDob: Validation.date only
            // checks format, so reject a future DOB before the folder
            // change below can apply (and be audited) on its own.
            if (dob != null && dob.isAfter(LocalDate.now(Clock.systemDefaultZone()))) {
                throw new IllegalArgumentException("Date of birth cannot be in the future.");
            }
            // Apply the folder change first: if it fails (duplicate folder
            // number, unknown shelf), the patient record stays untouched.
            Optional<FolderRecord> folder = archive.list().stream().filter(f -> f.patientId().equals(existing.id())).findFirst();
            if (folder.isPresent()) {
                FolderRecord previous = folder.get();
                archive.update(new FolderRecord(previous.id(), existing.id(), values[5], values[6], previous.archived(),
                        previous.archiveBox(), previous.status(), previous.borrower(), previous.department(),
                        previous.runner(), previous.dueDate(), LocalDate.now(Clock.systemDefaultZone()), previous.createdAt(),
                        previous.missingSince(), previous.claimByEmployeeId(), previous.claimRecordedBy(),
                        previous.claimAt(), previous.claimExpiresAt(), previous.reservedForRequestId(),
                        previous.reservedUntil(), values[7]), user.username());
            } else if (!values[5].isBlank() || !values[6].isBlank()) {
                Validation.required(values[5], "Folder number");
                Validation.required(values[6], "Shelf code");
                archive.create(existing.id(), values[5], values[6], values[7], user.username());
            }
            patient = patients.update(new Patient(existing.id(), values[0], values[2], dob, values[3], values[4], existing.createdAt()), user.username());
            showSuccess("Patient record updated.");
        }
        clearForm();
    }

    private void submitShelf(String[] values) throws IOException {
        int cramped = Validation.positiveInt(values[1], "Cramped from");
        int full = Validation.positiveInt(values[2], "Full at");
        if (editingId.isBlank()) {
            shelves.create(values[0], cramped, full, user.username());
            showSuccess("Shelf " + values[0].toUpperCase(Locale.ROOT) + " added.");
        } else {
            Shelf existing = shelves.list().stream().filter(s -> s.id().equals(editingId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Shelf no longer exists."));
            String code = Validation.required(values[0], "Shelf code").toUpperCase(Locale.ROOT);
            if (!existing.code().trim().equalsIgnoreCase(code)) {
                throw new IllegalArgumentException(
                        "Shelf code cannot be changed here; edit only the thresholds.");
            }
            shelves.update(existing.withThresholds(cramped, full), user.username());
            showSuccess("Shelf thresholds updated.");
        }
        clearForm();
    }

    private void submitCheckout(String[] values) throws IOException {
        employees.requireEligibleToBorrow(user);
        LocalDate due = Validation.date(values[4], "Due date", true);
        if (due.isBefore(LocalDate.now(Clock.systemDefaultZone()))) {
            throw new IllegalArgumentException("Due date cannot be in the past.");
        }
        FolderRecord folder = circulation.checkout(barcodes.normalizeScan(values[0]), values[1], values[2], values[3], due, user.username());
        showSuccess("Checked out " + folder.folderNumber() + " to " + folder.borrower() + ".");
        exitFolderForm();
    }

    private void submitReturn(String[] values) throws IOException {
        FolderRecord folder = circulation.returnFolder(barcodes.normalizeScan(values[0]), values[1], user.username());
        showSuccess("Returned " + folder.folderNumber() + ".");
        exitFolderForm();
    }

    private void submitTransfer(String[] values) throws IOException {
        FolderRecord folder = circulation.transfer(barcodes.normalizeScan(values[0]), values[1], values[2], values[3], user.username());
        showSuccess("Transferred " + folder.folderNumber() + " to " + folder.department() + ".");
        exitFolderForm();
    }

    private void printSelectedLabel() throws IOException {
        FolderRecord folder = currentScreenId() == ScreenId.ARCHIVE
                ? selectedArchive() : selectedFolderForFind();
        if (folder == null) {
            showError("Select a folder first.");
            return;
        }
        var label = barcodes.exportLabel(folder);
        showSuccess("Label for " + folder.folderNumber() + " saved to " + label + ".");
    }

    private void startFromSelected(FormKind kind) throws IOException {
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
        formKind = kind;
        editingId = "";
        List<String> labels;
        List<String> placeholders;
        List<String> values = new ArrayList<>();
        if (kind == FormKind.CHECKOUT) {
            labels = List.of("Folder no.", "Borrower", "Ward / dept", "Runner", "Due date");
            placeholders = List.of("e.g. F-00001", "borrower name", "ward or department", "nurse / orderly", "YYYY-MM-DD");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(""); values.add(""); values.add(""); values.add(LocalDate.now(Clock.systemDefaultZone()).plusDays(policies.loadOrDefaults().loanDays()).format(DATE));
        } else if (kind == FormKind.RETURN) {
            labels = List.of("Folder no.", "Returned by");
            placeholders = List.of("e.g. F-00001", "person returning folder");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(folder == null ? "" : (folder.runner().isBlank() ? folder.borrower() : folder.runner()));
        } else {
            labels = List.of("Folder no.", "From ward", "To ward", "Runner");
            placeholders = List.of("e.g. F-00001", "current ward", "destination ward", "runner name");
            values.add(folder == null ? "" : folder.folderNumber());
            values.add(folder == null ? "" : folder.department()); values.add(""); values.add("");
        }
        createFields(labels, placeholders, values);
    }

    private void startEmployeeForm(Employee employee) {
        if (!Roles.canManageEmployees(user)) {
            if (formKind != FormKind.NONE) {
                clearForm();
            }
            showError("Administrator access is required to manage employee accounts.");
            return;
        }
        formKind = FormKind.EMPLOYEE;
        editingId = employee == null ? "" : employee.id();
        if (employee == null) {
            createFields(
                    List.of("Username", "Full name", "Role", "Hospital ID", "Department", "Schedule", "Password", "Recovery code"),
                    List.of("login name", "full name", "Doctor / Nurse / Clerk / Receptionist", "physical ID number",
                            "ward or office", "required for doctors", "8+ characters", "8+ characters"),
                    List.of("", "", "", "", "", "", "", ""));
        } else {
            createFields(
                    List.of("Full name", "Role", "Hospital ID", "Department", "Schedule", "Active (yes/no)"),
                    List.of("full name", "Doctor / Nurse / Clerk / Receptionist", "physical ID number",
                            "ward or office", "required for doctors", "yes"),
                    List.of(employee.displayName(), employee.role(), employee.hospitalId(),
                            employee.department(), employee.schedule(), employee.active() ? "yes" : "no"));
        }
    }

    private void submitEmployee(String[] values) throws IOException {
        if (editingId.isBlank()) {
            Employee created = employees.create(user, values[0], values[1], values[2], values[3],
                    values[4], values[5], values[6], values[7]);
            showSuccess("Employee " + created.username() + " created and verified.");
        } else {
            Employee updated = employees.update(user, editingId, values[0], values[1], values[2],
                    values[3], values[4], activeValue(values[5]));
            showSuccess("Employee " + updated.username() + " updated.");
        }
        clearForm();
    }

    private void openPolicyForm() {
        // Reachable only via alt+p, which altAllowed gates to
        // Administrator/Records Officer before any discard prompt.
        contentZone = true;
        startPolicyForm();
    }

    private void startPolicyForm() {
        PolicyService.Policies current = policies.loadOrDefaults();
        formKind = FormKind.POLICY;
        editingId = "";
        createFields(
                List.of("Awaiting confirmation (days)", "Missing after (days)", "Claim validity (days)",
                        "Archive inactive (months)", "Reservation hold (hours)", "Reminder cooldown (hours)",
                        "Default cramped at", "Default full at", "Loan period (days)"),
                List.of("3", "7", "7", "6", "24", "24", "50", "60", "3"),
                List.of(String.valueOf(current.awaitingConfirmationDays()),
                        String.valueOf(current.missingAfterDays()),
                        String.valueOf(current.claimValidityDays()),
                        String.valueOf(current.archiveInactiveMonths()),
                        String.valueOf(current.reservationHoldHours()),
                        String.valueOf(current.reminderCooldownHours()),
                        String.valueOf(current.defaultCrampedAt()),
                        String.valueOf(current.defaultFullAt()), String.valueOf(current.loanDays())));
    }

    private void submitPolicy(String[] values) throws IOException {
        PolicyService.Policies requested = new PolicyService.Policies(
                Validation.positiveInt(values[0], "Awaiting confirmation days"),
                Validation.positiveInt(values[1], "Missing after days"),
                Validation.positiveInt(values[2], "Claim validity days"),
                Validation.positiveInt(values[3], "Archive inactive months"),
                Validation.positiveInt(values[4], "Reservation hold hours"),
                Validation.positiveInt(values[5], "Reminder cooldown hours"),
                Validation.positiveInt(values[6], "Default cramped at"),
                Validation.positiveInt(values[7], "Default full at"), Validation.positiveInt(values[8], "Loan period days"));
        policies.update(user, requested);
        showSuccess("Operational policies updated.");
        clearForm();
    }

    private void startPatientForm(Patient patient) throws IOException {
        if (!Roles.canManageFolders(user)) {
            if (formKind != FormKind.NONE) {
                clearForm();
            }
            showError("Administrator, Records Officer, or Clerk access is required "
                    + "to manage patients, folders, and shelves.");
            return;
        }
        List<String> labels = List.of("Patient no.", "Date of birth", "Full name", "Phone", "Notes",
                "Folder no.", "Shelf code", "Slot (optional)");
        List<String> placeholders = List.of("e.g. P-00001", "YYYY-MM-DD", "patient full name", "optional",
                "optional", "e.g. F-00001", "e.g. A-01", "e.g. row 2, bay 3");
        List<String> values = new ArrayList<>(List.of("", "", "", "", "", "", "", ""));
        if (patient != null) {
            values.set(0, patient.patientNumber());
            values.set(1, patient.dateOfBirth() == null ? "" : patient.dateOfBirth().format(DATE));
            values.set(2, patient.fullName()); values.set(3, patient.phone()); values.set(4, patient.notes());
            Optional<FolderRecord> folder = archive.list().stream().filter(f -> f.patientId().equals(patient.id())).findFirst();
            folder.ifPresent(f -> {
                values.set(5, f.folderNumber());
                values.set(6, f.shelfCode());
                values.set(7, f.slotLabel());
            });
        }
        // Publish form state only after the folder lookup above succeeded,
        // so a failed read cannot strand a half-open form with no fields.
        formKind = FormKind.PATIENT;
        editingId = patient == null ? "" : patient.id();
        createFields(labels, placeholders, values);
    }

    private void startShelfForm(Shelf shelf) {
        if (!Roles.canManageFolders(user)) {
            if (formKind != FormKind.NONE) {
                clearForm();
            }
            showError("Administrator, Records Officer, or Clerk access is required "
                    + "to manage patients, folders, and shelves.");
            return;
        }
        formKind = FormKind.SHELF;
        editingId = shelf == null ? "" : shelf.id();
        PolicyService.Policies current = policies.loadOrDefaults();
        List<String> labels = List.of("Shelf code", "Cramped from", "Full at");
        List<String> placeholders = List.of("e.g. A-01", String.valueOf(current.defaultCrampedAt()),
                String.valueOf(current.defaultFullAt()));
        List<String> values = shelf == null
                ? List.of("", String.valueOf(current.defaultCrampedAt()), String.valueOf(current.defaultFullAt()))
                : List.of(shelf.code(), String.valueOf(shelf.crampedAt()), String.valueOf(shelf.fullAt()));
        createFields(labels, placeholders, values);
    }

    private void createFields(List<String> labels, List<String> placeholders, List<String> values) {
        queryFocused = false;
        queryInput.blur();
        tableFocused = false;
        fields = new ArrayList<>();
        fieldLabels = new ArrayList<>(labels);
        for (int i = 0; i < labels.size(); i++) {
            TextInput input = makeInput(placeholders.get(i));
            input.setValue(values.get(i));
            if ((formKind == FormKind.CHECKOUT && i == 4) || (formKind == FormKind.PATIENT && i == 1)) {
                input.setCharLimit(10);
            }
            fields.add(input);
        }
        fieldFocus = 0;
        fieldInitialValues = new ArrayList<>(values);
        focusField(0);
    }

    private void clearForm() {
        formKind = FormKind.NONE;
        editingId = "";
        fields.clear();
        fieldLabels.clear();
        fieldInitialValues.clear();
        pendingShortcut = null;
        tableCursor = 0;
        queryFocused = currentScreenId() == ScreenId.FIND;
        tableFocused = contentZone && currentScreenId() != ScreenId.FIND;
        if (queryFocused) queryInput.focus(); else queryInput.blur();
    }

    private void exitFolderForm() {
        clearForm();
        screen = 0;
        contentZone = true;
        queryFocused = true;
        tableFocused = false;
        queryInput.focus();
    }

    private void setupAuth(AuthView next) {
        authView = next;
        List<String> placeholders = switch (next) {
            case LOGIN -> List.of("username", "password");
            case REGISTER -> List.of("username", "display name", "role (Clerk or Receptionist)", "password (8+ chars)", "recovery code (8+ chars)");
            case RECOVER -> List.of("username", "recovery code", "new password (8+ chars)", "new recovery code (8+ chars)");
        };
        authInputs = new TextInput[placeholders.size()];
        for (int i = 0; i < placeholders.size(); i++) {
            authInputs[i] = makeInput(placeholders.get(i));
            if ((next == AuthView.LOGIN && i == 1) || (next == AuthView.REGISTER && i == 3)
                    || (next == AuthView.RECOVER && (i == 2 || i == 3))) {
                authInputs[i].setEchoMode(EchoMode.EchoPassword);
                authInputs[i].setEchoCharacter('•');
            }
        }
        authFocus = 0;
        focusAuth(0);
        notice = "";
    }

    private TextInput makeInput(String placeholder) {
        TextInput input = new TextInput();
        input.setPrompt("› ");
        input.setPlaceholder(placeholder);
        input.setWidth(Math.min(44, Math.max(24, width / 3)));
        input.setCharLimit(120);
        input.setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
        input.setTextStyle(TuiStyles.NORMAL.copy());
        input.cursor().setStyle(TuiStyles.TITLE.copy());
        // Default blinking block cursor (Bubbles default): blink ticks are
        // forwarded to the focused input in update().
        return input;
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
        for (TextInput field : fields) {
            field.blur();
            field.setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
            field.setTextStyle(TuiStyles.NORMAL.copy());
        }
    }

    private void focusContentInput() {
        if (formKind != FormKind.NONE && !fields.isEmpty()) {
            focusField(fieldFocus);
        } else if (currentScreenId() == ScreenId.FIND) {
            queryFocused = true;
            tableFocused = false;
            queryInput.focus();
        } else if (formKind == FormKind.NONE) {
            tableFocused = true;
        }
    }

    private void focusAuth(int index) {
        if (authInputs.length == 0) return;
        authFocus = wrap(index, authInputs.length);
        for (int i = 0; i < authInputs.length; i++) {
            if (i == authFocus) {
                authInputs[i].focus();
                authInputs[i].setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
                authInputs[i].setTextStyle(TuiStyles.NORMAL.copy());
            } else {
                authInputs[i].blur();
                authInputs[i].setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
                // Keep entered text in the normal foreground so it does not
                // look like gray placeholder text once the field loses focus.
                authInputs[i].setTextStyle(TuiStyles.NORMAL.copy());
            }
        }
    }

    private void focusField(int index) {
        if (fields.isEmpty()) return;
        fieldFocus = wrap(index, fields.size());
        for (int i = 0; i < fields.size(); i++) {
            if (i == fieldFocus) {
                fields.get(i).focus();
                fields.get(i).setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
                fields.get(i).setTextStyle(TuiStyles.SELECTED.copy());
            } else {
                fields.get(i).blur();
                fields.get(i).setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
                fields.get(i).setTextStyle(TuiStyles.NORMAL.copy());
            }
        }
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
        tableFocused = contentZone && currentScreenId() != ScreenId.FIND && formKind == FormKind.NONE;
        if (queryFocused) queryInput.focus(); else queryInput.blur();
        if (!contentZone) blurContentInputs();
    }

    private void moveTable(int delta) {
        try {
            int size = currentRows().size();
            if (size == 0) return;
            tableCursor = Math.max(0, Math.min(size - 1, tableCursor + delta));
            if (table != null) table.setCursor(tableCursor);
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
        return null;
    }

    private List<?> currentRows() throws IOException {
        if (overlay == Overlay.MISSING) {
            return missingRows();
        }
        if (overlay == Overlay.INBOX) {
            return notifications.inbox(user);
        }
        if (overlay == Overlay.REQUESTS) {
            return requestRows();
        }
        if (overlay == Overlay.CANDIDATES) {
            return candidateRows();
        }
        return switch (currentScreenId()) {
            case FIND -> findFolders();
            case SHELVES -> shelves.views();
            case ARCHIVE -> archive.list().stream().filter(FolderRecord::archived).toList();
            case REQUESTS -> requestRows();
            case LOGS -> logEntries();
            case PATIENTS -> patients.list();
            case EMPLOYEES -> employees.list();
            default -> List.of();
        };
    }

    private void refreshTable() throws IOException {
        tableBuiltThisPass = true;
        // Row/column building dominates rendering at large data volumes and
        // the tall-terminal two-pass view builds the table twice per frame.
        // Cache the built rows keyed by screen/overlay/query plus every
        // record file's stamp; any service write changes a stamp and
        // invalidates. Table height/cursor are applied fresh per pass.
        String cacheKey = tableCacheKey();
        List<Column> columns = null;
        List<Row> rows = null;
        if (cacheKey != null && cacheKey.equals(tableCacheKey) && tableCacheRows != null) {
            columns = tableCacheColumns;
            rows = tableCacheRows;
            shelfStatuses = tableCacheShelfStatuses;
            table = makeTable(columns, rows);
            if (table != null) table.setCursor(Math.min(tableCursor, Math.max(0, table.getRows().size() - 1)));
            return;
        }
        if (overlay == Overlay.MISSING) {
            List<MissingService.MissingView> viewList = missingRows();
            List<Row> tableRows = viewList.stream().map(this::missingRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " SHELF", " HOLDER", " RUNNER", " DUE", " AGE", " CLAIM", " REMINDED"),
                    tableRows, new int[]{10, 11, 7, 10, 9, 9, 9, 10, 13});
            rows = tableRows;
        } else if (overlay == Overlay.INBOX) {
            List<Notification> notificationList = notifications.inbox(user);
            List<Row> tableRows = notificationList.stream().map(this::notificationRow).toList();
            columns = fitColumns(List.of("WHEN", " TYPE", " FOLDER", " MESSAGE", " STATE"),
                    tableRows, new int[]{16, 16, 9, 28, 7});
            rows = tableRows;
        } else if (overlay == Overlay.REQUESTS
                || (currentScreenId() == ScreenId.REQUESTS && overlay == Overlay.NONE)) {
            List<FolderRequest> requestList = requestRows();
            List<Row> tableRows = requestList.stream().map(this::requestRow).toList();
            columns = fitColumns(List.of("PRIORITY", " FOLDER", " REQUESTER", " WARD", " STATUS", " HOLD", " CREATED"),
                    tableRows, new int[]{9, 10, 12, 10, 9, 13, 12});
            rows = tableRows;
        } else if (overlay == Overlay.CANDIDATES) {
            List<FolderRecord> folderList = candidateRows();
            List<Row> tableRows = folderList.stream().map(this::candidateRow).toList();
            columns = fitColumns(List.of("SELECT", " FOLDER", " PATIENT", " SHELF", " SLOT", " LAST ACTIVITY", " HOLDER", " REASON"),
                    tableRows, new int[]{6, 10, 12, 7, 6, 12, 10, 18});
            rows = tableRows;
        } else if (currentScreenId() == ScreenId.FIND) {
            List<FolderRecord> folderList = findFolders();
            List<Row> tableRows = folderList.stream().map(this::folderRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " LOCATION", " STATUS", " HOLDER", " RUNNER"),
                    tableRows, new int[]{10, 13, 11, 9, 9, 9});
            rows = tableRows;
        } else if (currentScreenId() == ScreenId.SHELVES) {
            List<ShelfService.ShelfView> views = shelves.views();
            // Track each row's actual status so coloring follows the row,
            // not a status word appearing in the shelf code.
            shelfStatuses = views.stream().map(ShelfService.ShelfView::status).toList();
            columns = List.of(new Column("SHELF", 10), new Column("FOLDERS", 13), new Column("FILL", 26), new Column("STATUS", 16));
            rows = views.stream().map(this::shelfRow).toList();
        } else if (currentScreenId() == ScreenId.ARCHIVE) {
            List<FolderRecord> folderList = archive.list().stream().filter(FolderRecord::archived).toList();
            List<Row> tableRows = folderList.stream().map(this::archiveRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " BOX", " STATUS"),
                    tableRows, new int[]{10, 13, 9, 9});
            rows = tableRows;
        } else if (currentScreenId() == ScreenId.PATIENTS) {
            List<Patient> patientList = patients.list();
            List<FolderRecord> folders = archive.list();
            Map<String, Long> folderCounts = new HashMap<>();
            for (FolderRecord folder : folders) folderCounts.merge(folder.patientId(), 1L, Long::sum);
            List<Row> tableRows = patientList.stream().map(patient -> new Row(
                    patient.patientNumber(), " " + patient.fullName(), " " + date(patient.dateOfBirth()),
                    " " + (patient.phone() == null || patient.phone().isBlank() ? "-" : patient.phone()),
                    " " + folderCounts.getOrDefault(patient.id(), 0L))).toList();
            columns = fitColumns(List.of("PATIENT NO", " FULL NAME", " DOB", " PHONE", " FOLDERS"),
                    tableRows, new int[]{12, 14, 8, 10, 9});
            rows = tableRows;
        } else if (currentScreenId() == ScreenId.LOGS) {
            List<LogEntry> logEntries = logEntries();
            List<Row> tableRows = logEntries.stream().map(t -> new Row(
                    t.timestamp() == null ? "-" : t.timestamp().toString().replace('T', ' '),
                    " " + t.action(), " " + t.folderNumber(), " " + t.note())).toList();
            // Minimums sum to 48 (<= the 76 available at 80 columns) so
            // fitColumns can always shrink this table to fit narrow widths.
            columns = fitColumns(List.of("WHEN", " ACTION", " FOLDER", " DETAIL"),
                    tableRows, new int[]{12, 7, 8, 21});
            rows = tableRows;
        } else if (currentScreenId() == ScreenId.EMPLOYEES) {
            List<Employee> employeeList = employees.list();
            List<Row> tableRows = employeeList.stream().map(this::employeeRow).toList();
            columns = fitColumns(List.of("USERNAME", " FULL NAME", " ROLE", " HOSPITAL ID", " SCHEDULE", " STATUS"),
                    tableRows, new int[]{12, 16, 12, 12, 12, 10});
            rows = tableRows;
        }
        if (columns == null || rows == null) {
            // No table branch (folder-form screens): keep the previous table.
            return;
        }
        if (cacheKey != null) {
            tableCacheKey = cacheKey;
            tableCacheColumns = columns;
            tableCacheRows = rows;
            tableCacheShelfStatuses = currentScreenId() == ScreenId.SHELVES && overlay == Overlay.NONE ? shelfStatuses : null;
            if (currentScreenId() == ScreenId.SHELVES && overlay == Overlay.NONE) {
                // shelfStatuses already set by the shelf branch above.
            } else {
                shelfStatuses = null;
            }
        } else if (!(currentScreenId() == ScreenId.SHELVES && overlay == Overlay.NONE)) {
            shelfStatuses = null;
        }
        table = makeTable(columns, rows);
        if (table != null) table.setCursor(Math.min(tableCursor, Math.max(0, table.getRows().size() - 1)));
    }

    private String tableCacheKey() {
        StringBuilder stamps = new StringBuilder();
        for (String file : List.of(Storage.EMPLOYEES, Storage.PATIENTS, Storage.FOLDERS, Storage.SHELVES,
                Storage.LOGS, Storage.NOTIFICATIONS, Storage.REQUESTS)) {
            String stamp = storage.recordStamp(file);
            if (stamp == null) {
                return null;
            }
            stamps.append(stamp).append(';');
        }
        // Policy-derived rows (archive candidates, missing-stage labels)
        // must refresh when config/policies.json changes (e.g. an Alt+P
        // edit), even though no record file changed. Stamp the config
        // file itself; adding "policies.json" to the record list above
        // would wrongly stamp records/policies.json.
        String policyStamp = policiesStamp();
        if (policyStamp == null) {
            return null;
        }
        stamps.append("policies:").append(policyStamp).append(';');
        // Minute precision so Reserved/claim labels refresh after an
        // intra-day hold expiry, not only at midnight.
        String minute = Instant.now(Clock.systemDefaultZone()).truncatedTo(ChronoUnit.MINUTES).toString();
        return screen + "|" + overlay + "|" + missingTab + "|" + (user == null ? "" : user.id())
                + "|" + (queryInput == null ? "" : queryInput.value())
                + "|" + candidateSelection.hashCode() + "|" + width
                + "|" + LocalDate.now(Clock.systemDefaultZone()) + "|" + minute + "|" + stamps;
    }

    /**
     * mtime+size stamp of {@code config/policies.json}, mirroring
     * {@code Storage.recordStamp} (which only stamps record files).
     * Empty string when the file does not exist yet; null when it cannot
     * be stamped (callers must not cache then).
     */
    private String policiesStamp() {
        if (!(storage instanceof Storage concrete)) {
            // RecordStore exposes no config path; never cache blind.
            return null;
        }
        Path path = concrete.getPath("config", PolicyService.FILE);
        if (Files.notExists(path)) {
            return "";
        }
        try {
            return Files.getLastModifiedTime(path) + "|" + Files.size(path);
        } catch (IOException e) {
            return null;
        }
    }

    private Table makeTable(List<Column> columns, List<Row> rows) {
        Styles styles = Styles.defaultStyles()
                .header(TuiStyles.HEADING.copy())
                // Avoid a foreground ANSI reset inside each cell; it otherwise
                // masks the selected background between columns.
                .cell(Style.newStyle())
                .selected(TuiStyles.SELECTED.copy());
        return Table.create().columns(columns).rows(rows)
                .height(tableHeight()).width(Math.max(1, width - TuiStyles.panel(false).getHorizontalFrameSize()))
                .focused(contentZone && formKind == FormKind.NONE).styles(styles);
    }

    private List<Column> fitColumns(List<String> headers, List<Row> rows, int[] minimums) {
        int[] widths = new int[headers.size()];
        int total = 0;
        for (int i = 0; i < headers.size(); i++) {
            widths[i] = Math.max(headers.get(i).length(), minimums[i]);
            for (Row row : rows) widths[i] = Math.max(widths[i], row.at(i).length());
            total += widths[i];
        }

        // Keep content-sized columns on wide terminals. Only shrink when the
        // terminal cannot fit the natural widths, preserving a one-character
        // gap at the start of each column after the first.
        int available = Math.max(1, width - TuiStyles.panel(false).getHorizontalFrameSize());
        List<Integer> shrinkOrder = new ArrayList<>();
        for (int i = 0; i < headers.size(); i++) shrinkOrder.add(i);
        shrinkOrder.sort(Comparator.comparingInt((Integer i) -> widths[i] - minimums[i]).reversed());
        for (int index : shrinkOrder) {
            int reduction = Math.min(Math.max(0, total - available), widths[index] - minimums[index]);
            widths[index] -= reduction;
            total -= reduction;
        }

        // Add at most two spare cells to each column when space is available,
        // so adjacent values get breathing room without spreading across wide screens.
        int spare = Math.max(0, available - total);
        for (int pass = 0; pass < 2 && spare > 0; pass++) {
            for (int i = 0; i < widths.length - 1 && spare > 0; i++) {
                widths[i]++;
                spare--;
            }
        }

        List<Column> columns = new ArrayList<>(headers.size());
        for (int i = 0; i < headers.size(); i++) columns.add(new Column(headers.get(i), widths[i]));
        return columns;
    }

    private void resizeTable() {
        if (table != null) {
            table.setWidth(Math.max(1, width - TuiStyles.panel(false).getHorizontalFrameSize()));
            table.setHeight(tableHeight());
        }
        for (TextInput input : fields) input.setWidth(Math.min(44, Math.max(24, width / 3)));
        for (TextInput input : authInputs) input.setWidth(Math.min(44, Math.max(24, width / 3)));
        if (queryInput != null) queryInput.setWidth(Math.min(44, Math.max(24, width / 3)));
    }

    private List<FolderRecord> findFolders() throws IOException {
        if (findFoldersCache != null) {
            return findFoldersCache;
        }
        String rawQuery = queryInput == null ? "" : queryInput.value();
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        String scanned = barcodes.normalizeScan(rawQuery);
        Map<String, String> names = patientNames();
        findFoldersCache = archive.list().stream().filter(folder -> {
            if (q.isBlank()) {
                return true;
            }
            String haystack = folder.folderNumber() + " " + names.getOrDefault(folder.patientId(), "") + " "
                    + CirculationService.location(folder) + " " + folder.borrower() + " " + folder.runner() + " "
                    + folder.department() + " " + folder.status() + " " + plainStatusLabel(folder);
            if (haystack.toLowerCase(Locale.ROOT).contains(q)) {
                return true;
            }
            // Scanner input may differ in case or contain stray whitespace
            // (for example "f- 00001"); match it against the same fields
            // with whitespace removed and case folded, like typed search.
            return !scanned.isEmpty() && barcodes.normalizeScan(haystack).contains(scanned);
        }).toList();
        return findFoldersCache;
    }

    /** Drops per-cycle render caches so the next read sees fresh records. */
    private void clearRenderCaches() {
        patientNamesCache = null;
        findFoldersCache = null;
    }

    /**
     * Patient id → name map built from one {@code patients.list()} read and
     * reused for every row in the current update/view cycle. Without this,
     * rendering a table re-reads patients.json once per row.
     */
    private Map<String, String> patientNames() throws IOException {
        if (patientNamesCache == null) {
            Map<String, String> names = new HashMap<>();
            for (Patient patient : patients.list()) names.put(patient.id(), patient.fullName());
            patientNamesCache = names;
        }
        return patientNamesCache;
    }

    private List<LogEntry> logEntries() throws IOException {
        return circulation.logEntriesFor(user);
    }

    private Row folderRow(FolderRecord folder) {
        return new Row(folder.folderNumber() + (folder.archived() ? " *" : ""), " " + patientName(folder),
                " " + CirculationService.location(folder), " " + plainStatusLabel(folder),
                " " + (folder.borrower().isBlank() ? "-" : folder.borrower()),
                " " + (folder.runner().isBlank() ? "-" : folder.runner()));
    }

    private Row employeeRow(Employee employee) {
        return new Row(employee.username(), " " + employee.displayName(), " " + employee.role(),
                " " + (employee.hospitalId().isBlank() ? "-" : employee.hospitalId()),
                " " + (employee.schedule().isBlank() ? "-" : employee.schedule()),
                " " + (employee.active() ? (employee.verified() ? "Verified" : "Pending") : "Inactive"));
    }

    private Row missingRow(MissingService.MissingView view) {
        FolderRecord folder = view.folder();
        String age = (folder.status() == FolderStatus.MISSING ? view.daysMissing() + "d missing"
                : view.daysOverdue() + "d late");
        String reminded = view.lastReminder() == null ? "-"
                : view.lastReminder().toString().replace('T', ' ').replace("Z", "");
        return new Row(folder.folderNumber(), " " + patientName(folder), " " + folder.shelfCode(),
                " " + (folder.borrower().isBlank() ? "-" : folder.borrower()),
                " " + (folder.runner().isBlank() ? "-" : folder.runner()),
                " " + date(folder.dueDate()), " " + age,
                " " + (view.claimant().isBlank() ? "-" : view.claimant()),
                " " + reminded);
    }

    private Row notificationRow(Notification notification) {
        String when = notification.createdAt() == null ? "-"
                : notification.createdAt().toString().replace('T', ' ').replace("Z", "");
        return new Row(when, " " + notification.type().replace('_', ' '), " " + notification.folderNumber(),
                " " + notification.message(), " " + (notification.unread() ? "Unread" : "Read"));
    }

    private Row requestRow(FolderRequest request) {
        String hold = request.reservedUntil() == null ? "-"
                : request.reservedUntil().toString().replace('T', ' ').replace("Z", "");
        String created = request.createdAt() == null ? "-"
                : request.createdAt().toString().replace('T', ' ').replace("Z", "");
        return new Row(request.priority().name(), " " + request.folderNumber(), " " + request.requesterName(),
                " " + request.department(), " " + request.status().name(), " " + hold, " " + created);
    }

    private Row candidateRow(FolderRecord folder) {
        String selected = candidateSelection.contains(folder.id()) ? "[x]" : "[ ]";
        String holder = folder.borrower().isBlank() ? "-" : folder.borrower();
        return new Row(selected, " " + folder.folderNumber(), " " + patientName(folder),
                " " + folder.shelfCode(), " " + (folder.slotLabel().isBlank() ? "-" : folder.slotLabel()),
                " " + date(folder.lastActivity()), " " + holder, " " + archive.candidateReason(folder));
    }

    private Row shelfRow(ShelfService.ShelfView view) {
        Shelf shelf = view.shelf();
        int width = 20;
        int fill = shelf.fullAt() <= 0 ? 0
                : Math.max(0, Math.min(width, (int) Math.round((double) view.occupied() / shelf.fullAt() * width)));
        String bar = "█".repeat(fill) + "░".repeat(Math.max(0, width - fill));
        return new Row(shelf.code(), view.occupied() + " / " + shelf.fullAt(), bar, capacityLabel(view.status()));
    }

    private static String capacityLabel(ShelfService.CapacityStatus status) {
        return status == ShelfService.CapacityStatus.CROWDED ? "CRAMPED" : status.name().replace('_', ' ');
    }

    private Row archiveRow(FolderRecord folder) {
        return new Row(folder.folderNumber() + " *", " " + patientName(folder), " " + folder.archiveBox(),
                " " + plainStatusLabel(folder));
    }

    private String plainStatusLabel(FolderRecord folder) {
        if (folder.archived() && folder.status() == FolderStatus.ON_SHELF) return "Archived *";
        if (folder.hasActiveReservation(Instant.now(Clock.systemDefaultZone()))) return "Reserved";
        return switch (folder.status()) {
            case ON_SHELF -> "On shelf";
            case BORROWED -> "Borrowed";
            case MISSING -> "Missing";
        };
    }

    private String screenBody() throws IOException {
        String body;
        if (formKind != FormKind.NONE) {
            body = formBody();
        } else if (overlay == Overlay.MISSING) {
            body = missingBody();
        } else if (overlay == Overlay.INBOX) {
            body = inboxBody();
        } else if (overlay == Overlay.REQUESTS) {
            body = requestsBody();
        } else if (overlay == Overlay.CANDIDATES) {
            body = candidatesBody();
        } else {
            body = switch (currentScreenId()) {
            case FIND -> findBody();
            case CHECKOUT, RETURN, TRANSFER -> formBody();
            case SHELVES -> shelvesBody();
            case ARCHIVE -> archiveBody();
            case REQUESTS -> requestsBody();
            case LOGS -> logsBody();
            case PATIENTS -> patientsBody();
            case EMPLOYEES -> employeesBody();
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

    /** Colors statuses after layout, so escape codes never affect column widths. */
    private String tableView() {
        String selected = TuiStyles.openingCode(TuiStyles.SELECTED);
        String[] lines = table.view().split("\n", -1);
        // Shelf rows: the first line carrying the fill bar ends the header,
        // and the table viewport shows only rows from its scrolled start
        // (tui4j updateViewport: clamp(cursor-visibleRows+1, 0, cursor)).
        // Mirror that start instead of assuming row 0 is visible, and count
        // data rows positionally after the header (up to the visible count,
        // skipping blank padding) rather than by bar characters on each
        // line, so a shelf code containing a bar character cannot miscount.
        // In the ultra header-only case there is no bar line: headerLines
        // is all lines and no data rows are counted.
        int shelfHeaderLines = lines.length;
        int shelfVisibleRows = 0;
        int shelfRowIndex = 0;
        if (currentScreenId() == ScreenId.SHELVES) {
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("█") || lines[i].contains("░")) {
                    shelfHeaderLines = i;
                    break;
                }
            }
            if (table != null) {
                shelfVisibleRows = Math.max(1, table.height() - shelfHeaderLines);
                int rowCount = shelfStatuses != null ? shelfStatuses.size()
                        : table.getRows() == null ? 0 : table.getRows().size();
                if (rowCount > 0) {
                    int effectiveCursor = Math.max(0, Math.min(tableCursor, rowCount - 1));
                    shelfRowIndex = Math.max(0,
                            Math.min(effectiveCursor, effectiveCursor - shelfVisibleRows + 1));
                }
            }
        }
        int shelfRowsSeen = 0;
        for (int i = 0; i < lines.length; i++) {
            // Count shelf data rows in order (before any continue below) so
            // each row is colored by its own tracked status, not by a status
            // word appearing in the shelf code of an earlier/later row.
            ShelfService.CapacityStatus shelfStatus = null;
            if (currentScreenId() == ScreenId.SHELVES && i >= shelfHeaderLines && shelfRowsSeen < shelfVisibleRows
                    && !lines[i].replaceAll("\\u001B\\[[;?0-9]*[ -/]*[@-~]", "").isBlank()) {
                shelfStatus = shelfStatuses != null && shelfRowIndex < shelfStatuses.size()
                        ? shelfStatuses.get(shelfRowIndex) : null;
                shelfRowIndex++;
                shelfRowsSeen++;
            }
            if (!selected.isEmpty() && lines[i].contains(selected)) {
                if (tableFocused) {
                    // The selected row keeps one solid highlight.
                    continue;
                }
                // The table styles its cursor row even when unfocused; drop
                // the selection style so only a focused table highlights a row.
                lines[i] = lines[i].replace(selected, "");
            }
            final ShelfService.CapacityStatus rowShelfStatus = shelfStatus;
            lines[i] = switch (currentScreenId()) {
                case FIND, ARCHIVE -> colorFolderStatus(lines[i]);
                case SHELVES -> colorShelfStatus(lines[i], rowShelfStatus);
                default -> lines[i];
            };
        }
        return String.join("\n", lines);
    }

    private static String colorFolderStatus(String line) {
        return line.replace(" On shelf", " " + TuiStyles.OK_STYLE.render("On shelf"))
                .replace(" Borrowed", " " + TuiStyles.WARN_STYLE.render("Borrowed"))
                .replace(" Missing", " " + TuiStyles.CRIT_STYLE.render("Missing"))
                .replace(" Archived *", " " + TuiStyles.ARCHIVE_STYLE.render("Archived *"));
    }

    private static Style shelfStyle(ShelfService.CapacityStatus status) {
        return switch (status) {
            case AVAILABLE -> TuiStyles.OK_STYLE;
            case CROWDED -> TuiStyles.WARN_STYLE;
            case FULL, OVER_CAPACITY -> TuiStyles.CRIT_STYLE;
        };
    }

    /**
     * Colors the fill bar and the trailing status-cell label for one row.
     * The label replaced is only the last occurrence (the status column),
     * so a shelf code such as "AVAILABLE-1" is never colored as a status.
     * When the row's tracked status is unknown, only a label at the very
     * end of the (trimmed) line counts as the status.
     */
    private static String colorShelfStatus(String line, ShelfService.CapacityStatus status) {
        if (status != null) {
            String label = capacityLabel(status);
            Style style = shelfStyle(status);
            String colored = line.replaceAll("[█░]+", style.render("$0"));
            int index = colored.lastIndexOf(label);
            if (index < 0) {
                return colored;
            }
            return colored.substring(0, index) + style.render(label)
                    + colored.substring(index + label.length());
        }
        // Fallback: trailing status-column occurrence only (longest first).
        for (ShelfService.CapacityStatus candidate : List.of(
                ShelfService.CapacityStatus.OVER_CAPACITY, ShelfService.CapacityStatus.AVAILABLE,
                ShelfService.CapacityStatus.CROWDED, ShelfService.CapacityStatus.FULL)) {
            String label = capacityLabel(candidate);
            Style style = shelfStyle(candidate);
            String colored = line.replaceAll("[█░]+", style.render("$0"));
            int end = colored.length();
            while (end > 0 && colored.charAt(end - 1) == ' ') {
                end--;
            }
            if (colored.substring(0, end).endsWith(label)) {
                int index = end - label.length();
                return colored.substring(0, index) + style.render(label) + colored.substring(end);
            }
        }
        return line;
    }

    private String findBody() throws IOException {
        refreshTable();
        StringBuilder body = new StringBuilder();
        body.append(TuiStyles.tintPlaceholder(queryInput.view())).append("\n");
        List<FolderRecord> rows = findFolders();
        body.append(rows.isEmpty() ? TuiStyles.HELP.render("No folders to display.") : tableView()).append("\n\n");
        FolderRecord selected = selectedFolderForFind();
        if (selected != null) {
            body.append(TuiStyles.LABEL.render("Selected")).append("  ").append(folderDetails(selected));
        }
        if (user != null && Roles.requiresVerification(user.role()) && !user.verified()) {
            body.append("\n").append(TuiStyles.WARN_STYLE.render(
                    "Account pending verification — ask an administrator to verify your "
                            + "hospital ID before checking out folders. You can still queue a request."));
        }
        // Only actions this role holds (§5.2); services re-check regardless.
        List<String> hints = new ArrayList<>(List.of("type/scan search", "↑↓ select", "Enter"));
        if (Capability.CHECKOUT.allows(user)) {
            hints.add("c check out");
        }
        hints.add("r return");
        hints.add("t transfer");
        if (Capability.ARCHIVE.allows(user)) {
            hints.add("a archive");
        }
        if (Capability.HANDLE_MISSING.allows(user)) {
            hints.add("m missing");
        }
        hints.add("b label");
        if (Capability.MANAGE_FOLDERS.allows(user)) {
            hints.add("d delete");
        }
        hints.add("q queue");
        hints.add("Esc menu");
        body.append("\n\n").append(TuiStyles.keyHints(String.join("  ", hints)));
        return body.toString();
    }

    private String patientsBody() throws IOException {
        refreshTable();
        List<Patient> rows = patients.list();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No patients yet. Press n to add a patient and folder.") : tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit  d delete  Esc menu");
    }

    private String employeesBody() throws IOException {
        // Administrator-only screen: the workspace filter guarantees it.
        refreshTable();
        List<Employee> rows = employees.list();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No employees yet. Press n to create the first account.") : tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit / verify  a activate/deactivate  Esc menu");
    }

    private String missingBody() throws IOException {
        refreshTable();
        List<MissingService.MissingView> rows = missingRows();
        String tabs = (missingTab == 0 ? TuiStyles.SELECTED.render(" Awaiting confirmation ")
                : TuiStyles.NORMAL.render(" Awaiting confirmation "))
                + "  "
                + (missingTab == 1 ? TuiStyles.SELECTED.render(" Missing ")
                : TuiStyles.NORMAL.render(" Missing "));
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render(missingTab == 0
                        ? "No folders are awaiting confirmation."
                        : "No folders are marked missing.")
                : tableView();
        return tabs + "\n\n" + tableText + "\n\n" + TuiStyles.keyHints(
                "←→ or 1/2 tab  b remind borrower  r remind runner  c record claim  m mark missing  f mark found  Esc back");
    }

    private String inboxBody() throws IOException {
        refreshTable();
        int unread = notifications.unreadCount(user);
        List<Notification> rows = notifications.inbox(user);
        String heading = TuiStyles.HEADING.render("Unread: " + unread);
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render("Your inbox is empty.")
                : tableView();
        return heading + "\n\n" + tableText + "\n\n"
                + TuiStyles.keyHints("↑↓ select  r / Enter mark read  a mark all read  Esc back");
    }

    private String requestsBody() throws IOException {
        refreshTable();
        List<FolderRequest> rows = requestRows();
        String heading = TuiStyles.HEADING.render("Active requests: " + rows.size());
        String tableText = rows.isEmpty()
                ? TuiStyles.HELP.render("No active requests. Press n to request a folder.")
                : tableView();
        String hints = Capability.RELEASE_HOLD.allows(user)
                ? "↑↓ select  n new  f fulfill  c cancel  x release hold  Esc back"
                : "↑↓ select  n new  f fulfill  c cancel  Esc back";
        return heading + "\n\n" + tableText + "\n\n" + TuiStyles.keyHints(hints);
    }

    private String candidatesBody() throws IOException {
        // Admin/Records Officer only: alt+a is gated and the menu is filtered.
        refreshTable();
        List<FolderRecord> rows = candidateRows();
        String heading = TuiStyles.HEADING.render("Candidates: " + rows.size()
                + "  ·  selected: " + candidateSelection.size()
                + "  ·  inactive months: " + archive.inactiveMonths());
        String tableText = rows.isEmpty()
                ? TuiStyles.OK_STYLE.render("No folders meet the archive inactivity rule right now.")
                : tableView();
        return heading + "\n\n" + tableText + "\n\n"
                + TuiStyles.keyHints("↑↓ select  space select  a approve selected  p approve all  Esc back");
    }

    private String shelvesBody() throws IOException {
        refreshTable();
        List<ShelfService.ShelfView> rows = shelves.views();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No shelves configured. Press n to add one.") : tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  n new  Enter edit thresholds  d delete  Esc menu");
    }

    private String archiveBody() throws IOException {
        refreshTable();
        List<FolderRecord> rows = archive.list().stream().filter(FolderRecord::archived).toList();
        return (rows.isEmpty() ? TuiStyles.HELP.render("No folders in long-term archive.") : tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ select  r restore to original shelf  b label  Alt+A candidates  Esc menu")
                + "\n" + TuiStyles.ARCHIVE_STYLE.render("* archived: searchable; restore before checkout");
    }

    private String logsBody() throws IOException {
        refreshTable();
        List<LogEntry> rows = logEntries();
        String scope = user != null && Roles.requiresVerification(user.role())
                ? TuiStyles.HELP.render("Your activity only") + "\n\n" : "";
        return scope + (rows.isEmpty() ? TuiStyles.HELP.render("No logs recorded yet.") : tableView())
                + "\n\n" + TuiStyles.keyHints("↑↓ scroll  l logout  Esc menu");
    }

    private String formBody() {
        String title = formTitle();
        StringBuilder body = new StringBuilder(TuiStyles.NORMAL.render(title)).append("\n\n");
        for (int i = 0; i < fields.size(); i++) {
            body.append(TuiStyles.LABEL.render(String.format("%-18s", fieldLabels.get(i)))).append(TuiStyles.tintPlaceholder(fields.get(i).view())).append("\n");
        }
        body.append("\n").append(TuiStyles.keyHints("↑↓ move between fields  Enter confirm  Esc cancel"));
        return body.toString();
    }

    private String formTitle() {
        return switch (formKind) {
            case PATIENT -> editingId.isBlank() ? "Add patient and folder" : "Edit patient and folder";
            case SHELF -> editingId.isBlank() ? "Add shelf" : "Edit shelf thresholds";
            case CHECKOUT -> "Check out";
            case RETURN -> "Return";
            case TRANSFER -> "Ward transfer";
            case EMPLOYEE -> editingId.isBlank() ? "Add employee" : "Edit / verify employee";
            case POLICY -> "Operational policies";
            case REQUEST -> "New folder request";
            case RELEASE -> "Release reservation hold";
            default -> "Form";
        };
    }

    private String folderDetails(FolderRecord folder) throws IOException {
        String detail = folder.folderNumber() + " · " + patientName(folder) + " · " + CirculationService.location(folder)
                + " · " + statusLabel(folder);
        if (folder.status() == FolderStatus.BORROWED) {
            detail += " · " + folder.borrower() + " / " + folder.department() + " · due " + date(folder.dueDate());
        }
        return detail;
    }

    private String panel(String title, String body, boolean focused, int panelWidth) {
        Style style = TuiStyles.panel(focused);
        return renderFullWidth(style, TuiStyles.HEADING.render(title.toUpperCase(Locale.ROOT)) + "\n" + body, panelWidth);
    }

    private int tableHeight() {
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
        return renderFullWidth(style, line1 + "\n" + line2, width);
    }

    private record StatCard(String label, int value, Style style) {
    }

    /** Per-role dashboard cards (§5.3); counts come from the scoped {@code statsFor}. */
    private String statsCards() throws IOException {
        DashboardStats s = dashboard.statsFor(user);
        int unread = user == null ? 0 : notifications.unreadCount(user);
        List<StatCard> cards;
        if (user != null && Roles.requiresVerification(user.role())) {
            cards = List.of(
                    new StatCard("MY BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("MY OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED FOR ME", s.reserved(), TuiStyles.TITLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        } else if (Capability.ARCHIVE.allows(user)) {
            cards = List.of(
                    new StatCard("TOTAL PATIENTS", s.patients(), TuiStyles.TITLE),
                    new StatCard("AVAILABLE SHELVES", s.availableShelves(), TuiStyles.OK_STYLE),
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("ARCHIVE READY", s.archiveCandidates(), TuiStyles.ARCHIVE_STYLE));
        } else if (Capability.MANAGE_FOLDERS.allows(user)) {
            cards = List.of(
                    new StatCard("TOTAL PATIENTS", s.patients(), TuiStyles.TITLE),
                    new StatCard("AVAILABLE SHELVES", s.availableShelves(), TuiStyles.OK_STYLE),
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        } else {
            cards = List.of(
                    new StatCard("BORROWED", s.borrowed(), TuiStyles.WARN_STYLE),
                    new StatCard("OVERDUE", s.overdue(), TuiStyles.WARN_STYLE),
                    new StatCard("AWAITING CONFIRM", s.awaitingConfirmation(), TuiStyles.WARN_STYLE),
                    new StatCard("RESERVED HOLDS", s.reserved(), TuiStyles.TITLE),
                    new StatCard("MISSING", s.missing(), TuiStyles.CRIT_STYLE),
                    new StatCard("UNREAD", unread, TuiStyles.TITLE));
        }
        int cardSpace = Math.max(1, width - 6);
        if (height < 34) {
            int count = Math.min(4, cards.size());
            return statRow(cards.subList(0, count), cardSpace, count);
        }
        int cols = cards.size() >= 7 ? 4 : 3;
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < cards.size(); i += cols) {
            rows.add(statRow(cards.subList(i, Math.min(i + cols, cards.size())), cardSpace, cols));
        }
        return Join.joinVertical(Position.Left, rows.toArray(new String[0]));
    }

    private String statRow(List<StatCard> row, int cardSpace, int cols) {
        int cardWidth = Math.max(1, cardSpace / cols);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                parts.add("  ");
            }
            StatCard card = row.get(i);
            parts.add(compactStatCard(card.label(), card.value(), card.style(), cardWidth));
        }
        return Join.joinHorizontal(Position.Top, parts.toArray(new String[0]));
    }

    private String compactStatCard(String label, int value, Style valueStyle, int cardWidth) {
        Style style = TuiStyles.panel(false).borderForeground(TuiStyles.LINE);
        return renderFullWidth(style, TuiStyles.LABEL.render(label + " ")
                + valueStyle.copy().bold(true).render(String.valueOf(value)), cardWidth);
    }

    private String menuBar() {
        Style menuStyle = TuiStyles.panel(false);
        int innerWidth = Math.max(1, width - menuStyle.getHorizontalFrameSize());
        List<ScreenDef> visible = visibleScreens();
        if (compactLayout) {
            // Single truncated line: heading plus as many whole menu tokens
            // as fit on one line (selected token keeps its styling).
            StringBuilder line = new StringBuilder(TuiStyles.HEADING.render("MENU"));
            int used = "MENU".length();
            boolean selectedFitted = false;
            for (int i = 0; i < visible.size(); i++) {
                String key = i == 9 ? "0" : String.valueOf(i + 1);
                String token = String.format(" %s %s ", key, visible.get(i).label());
                int separator = i == 0 ? 1 : 2;
                if (used + separator + token.length() > innerWidth) {
                    break;
                }
                line.append(" ".repeat(separator));
                line.append(i == screen ? (contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token)
                        : TuiStyles.NORMAL.render(token));
                if (i == screen) {
                    selectedFitted = true;
                }
                used += separator + token.length();
            }
            if (!selectedFitted && screen >= 0 && screen < visible.size()) {
                // The selected screen's token fell past the fitted prefix
                // (screens 5-10 at narrow widths): show just the label and
                // that token instead of omitting the selection entirely.
                String key = screen == 9 ? "0" : String.valueOf(screen + 1);
                String token = String.format(" %s %s ", key, visible.get(screen).label());
                int separator = 1;
                if ("MENU".length() + separator + token.length() <= innerWidth) {
                    line = new StringBuilder(TuiStyles.HEADING.render("MENU"));
                    line.append(" ".repeat(separator));
                    line.append((contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token));
                }
            }
            return renderFullWidth(menuStyle, line.toString(), width);
        }
        StringBuilder body = new StringBuilder();
        int currentWidth = 0;
        for (int i = 0; i < visible.size(); i++) {
            String key = i == 9 ? "0" : String.valueOf(i + 1);
            String token = String.format(" %s %s ", key, visible.get(i).label());
            int tokenWidth = token.length();
            int separatorWidth = currentWidth == 0 ? 0 : 2;
            if (currentWidth > 0 && currentWidth + separatorWidth + tokenWidth > innerWidth) {
                body.append('\n');
                currentWidth = 0;
                separatorWidth = 0;
            }
            if (separatorWidth > 0) body.append("  ");
            body.append(i == screen ? (contentZone ? TuiStyles.TITLE : TuiStyles.SELECTED).render(token) : TuiStyles.NORMAL.render(token));
            currentWidth += separatorWidth + tokenWidth;
        }
        return renderFullWidth(menuStyle, TuiStyles.HEADING.render("MENU") + "\n" + body, width);
    }

    private String footer() {
        // Colorize each shortcut group explicitly: keyHints() splits groups
        // on double spaces, but this line is single-spaced, which would
        // otherwise leave everything after the first token in one color.
        // Only shortcuts registered for this role are advertised (Phase 2).
        List<String> hintParts = new ArrayList<>(List.of(
                TuiStyles.keyHints("↑↓"),
                TuiStyles.keyHints("←→"),
                TuiStyles.keyHints("1-9/0")));
        if (Capability.MANAGE_FOLDERS.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+N patient"));
            hintParts.add(TuiStyles.keyHints("Alt+S shelf"));
        }
        if (Capability.OPERATIONAL_POLICIES.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+P policy"));
        }
        if (Capability.HANDLE_MISSING.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+M missing"));
        }
        hintParts.add(TuiStyles.keyHints("Alt+I inbox"));
        hintParts.add(TuiStyles.keyHints("q queue"));
        if (Capability.ARCHIVE.allows(user)) {
            hintParts.add(TuiStyles.keyHints("Alt+A archive"));
        }
        hintParts.add(TuiStyles.keyHints("Alt+Q logout"));
        String help = String.join(" ", hintParts);
        Style style = TuiStyles.panel(false);
        if (compactLayout) {
            // One truncated line: a notice (error/success) wins over the
            // shortcut help so it never gets clipped away.
            int innerWidth = Math.max(1, width - style.getHorizontalFrameSize());
            String single = notice != null && !notice.isBlank()
                    ? noticeStyle.render(notice) : help;
            return renderFullWidth(style, truncateVisible(single, innerWidth), width);
        }
        String text = help;
        if (notice != null && !notice.isBlank()) {
            text += "\n" + noticeStyle.render(notice);
        }
        return renderFullWidth(style, text, width);
    }

    /** Truncates a styled string to a visible width, keeping ANSI sequences intact. */
    private static String truncateVisible(String styled, int maxVisible) {
        if (maxVisible <= 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(styled.length());
        int visible = 0;
        int i = 0;
        // True while an SGR opening copied to the output has not yet been
        // closed by a copied reset, so truncation can close it iff needed.
        boolean styledOpen = false;
        boolean truncated = false;
        while (i < styled.length()) {
            char c = styled.charAt(i);
            if (c == '\u001B' && i + 1 < styled.length() && styled.charAt(i + 1) == '[') {
                int j = i + 2;
                while (j < styled.length() && !(styled.charAt(j) >= '@' && styled.charAt(j) <= '~')) {
                    j++;
                }
                int end = Math.min(styled.length(), j + 1);
                char finalByte = j < styled.length() ? styled.charAt(j) : '\0';
                String params = styled.substring(i + 2, Math.min(j, styled.length()));
                boolean reset = finalByte == 'm' && isSgrResetParams(params);
                if (visible >= maxVisible && !reset) {
                    // Budget already spent: never copy a dangling opening
                    // for a segment whose visible text will not be shown.
                    // Skip it and keep scanning so a following reset (the
                    // one closing the last visible segment) is still copied.
                    i = end;
                    continue;
                }
                out.append(styled, i, end);
                if (finalByte == 'm') {
                    styledOpen = !reset;
                }
                i = end;
                continue;
            }
            if (visible >= maxVisible) {
                truncated = true;
                break;
            }
            out.append(c);
            visible++;
            i++;
        }
        if (styledOpen && (truncated || visible >= maxVisible)) {
            out.append("\u001B[0m");
        }
        return out.toString();
    }

    /** True for SGR parameters that reset all attributes (empty, 0, or all-zero). */
    private static boolean isSgrResetParams(String params) {
        if (params.isEmpty()) {
            return true;
        }
        for (String part : params.split(";", -1)) {
            if (!part.isEmpty() && !part.equals("0")) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String view() {
        if (user == null) {
            try {
                return authView();
            } catch (Exception error) {
                Logs.error("Unable to render sign-in screen", error);
                return "LOCARIS\n\nUnable to render the sign-in screen: " + error.getMessage();
            }
        }
        clearRenderCaches();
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
                title = formKind == FormKind.NONE
                        ? visibleScreens().get(Math.max(0, Math.min(visibleScreens().size() - 1, screen))).label()
                        : formTitle();
            }
            String body = renderBodyOnce();
            String chrome = header() + "\n\n" + statsCards() + "\n\n" + menuBar() + "\n\n";
            String content = panel(title, body, contentZone, width);
            String top = chrome + content;
            String footer = footer();
            int footerLines = footer.split("\\R", -1).length;
            int rawFiller = height - top.split("\\R", -1).length - footerLines - 1;
            int fillerRows = Math.max(0, rawFiller);
            if (fillerRows > 0 && formKind == FormKind.NONE && tableBuiltThisPass) {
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
        tableBuiltThisPass = false;
        String body = screenBody();
        if (compactLayout) {
            // Trim blank spacer lines between body sections.
            body = body.replaceAll("\\n\\n+", "\n");
        }
        return body;
    }

    private String authView() {
        String title = switch (authView) {
            case LOGIN -> "Sign in";
            case REGISTER -> "Create account";
            case RECOVER -> "Recover account";
        };
        StringBuilder body = new StringBuilder();
        body.append(TuiStyles.TITLE.render("LOCARIS")).append("\n")
                .append(TuiStyles.SUBTITLE.render("Single Mode · local records room workstation")).append("\n\n")
                .append(TuiStyles.HEADING.render(title.toUpperCase(Locale.ROOT))).append("\n\n");
        for (TextInput input : authInputs) body.append(TuiStyles.tintPlaceholder(input.view())).append("\n");
        body.append("\n").append(TuiStyles.keyHints("↑↓/Tab cycle  Enter confirm  Ctrl+R register  Ctrl+F recover  Esc back/quit"));
        if (authView != AuthView.RECOVER) {
            body.append("\n").append(TuiStyles.HELP.render(
                    "New accounts need administrator activation before sign-in."));
        }
        if (!notice.isBlank()) body.append("\n\n").append(noticeStyle.render(notice));
        Style style = Style.newStyle().border(com.williamcallahan.tui4j.compat.lipgloss.border.StandardBorder.NormalBorder,
                        true, true, true, true).borderForeground(TuiStyles.ACCENT).padding(1, 2);
        int innerWidth = Math.max(1, width - style.getHorizontalFrameSize());
        int innerHeight = Math.max(1, height - style.getVerticalFrameSize());
        int bodyLines = body.toString().split("\\R", -1).length;
        for (int i = bodyLines; i < innerHeight; i++) body.append("\n").append(" ".repeat(innerWidth));
        return renderFullWidth(style, body.toString(), width);
    }

    private FolderRecord selectedFolderForFind() throws IOException {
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

    private void toggleSelectedEmployee() throws IOException {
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

    private void toggleArchiveSelected() throws IOException {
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

    private void restoreSelected() throws IOException { restoreSelected(selectedArchive()); }

    private void restoreSelected(FolderRecord folder) throws IOException {
        if (folder == null) { showError("Select an archived folder first."); return; }
        FolderRecord result = archive.restore(folder, user.username());
        circulation.restoreEvent(folder, result, user.username());
        tableCursor = 0;
        showSuccess(folder.folderNumber() + " restored to shelf " + folder.shelfCode() + ".");
    }

    private void markMissingSelected() throws IOException {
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

    private void requestDeleteFolder() throws IOException {
        if (selectedFolderForFind() == null) { showError("Select a folder first."); return; }
        pendingAction = PendingAction.DELETE_FOLDER;
        notice = "Press y to delete the selected folder or n to cancel.";
        noticeStyle = TuiStyles.WARN_STYLE;
    }

    private void requestDeletePatient() throws IOException {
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

    private void requestDeleteShelf() throws IOException {
        if (selectedShelf() == null) { showError("Select a shelf first."); return; }
        pendingAction = PendingAction.DELETE_SHELF;
        notice = "Press y to delete the selected shelf or n to cancel.";
        noticeStyle = TuiStyles.WARN_STYLE;
    }

    private String patientName(FolderRecord folder) {
        try {
            return patientNames().getOrDefault(folder.patientId(), "Unknown patient");
        } catch (IOException e) {
            return "Unknown patient";
        }
    }

    private String statusLabel(FolderRecord folder) {
        // Mirror plainStatusLabel's precedence (incl. the Reserved hold the
        // table shows) so the detail line never disagrees with the row.
        if (folder.archived() && folder.status() == FolderStatus.ON_SHELF) return TuiStyles.ARCHIVE_STYLE.render("Archived *");
        if (folder.hasActiveReservation(Instant.now(Clock.systemDefaultZone()))) return TuiStyles.TITLE.render("Reserved");
        if (folder.status() == FolderStatus.BORROWED) return TuiStyles.WARN_STYLE.render("Borrowed");
        if (folder.status() == FolderStatus.MISSING) return TuiStyles.CRIT_STYLE.render("Missing");
        return TuiStyles.OK_STYLE.render("On shelf");
    }

    private static String date(LocalDate date) {
        return date == null ? "-" : date.format(DATE);
    }

    private static int visibleWidth(String text) {
        return text == null ? 0 : text.length();
    }

    private static String renderFullWidth(Style style, String content, int targetWidth) {
        int requestedWidth = Math.max(1, targetWidth - style.getHorizontalFrameSize());
        String rendered = style.width(requestedWidth).render(content);
        int renderedWidth = rendered.lines().mapToInt(line -> line
                .replaceAll("\\u001B\\[[;?0-9]*[ -/]*[@-~]", "").length()).max().orElse(0);
        if (renderedWidth < targetWidth) {
            requestedWidth += targetWidth - renderedWidth;
            rendered = style.width(requestedWidth).render(content);
        }
        return rendered;
    }

    private static String fitRight(String text, int width) {
        String value = text == null ? "" : text;
        if (width <= 0) return "";
        if (value.length() >= width) return value.substring(0, width);
        return value + " ".repeat(width - value.length());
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

    /** Strict y/n parse for "Reserve when returned": anything ambiguous is rejected before the request is created. */
    private static boolean reserveWhenReturned(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.equals("n") || normalized.equals("no")
                || normalized.equals("false") || normalized.equals("0")) {
            return false;
        }
        if (normalized.equals("y") || normalized.equals("yes") || normalized.equals("true")
                || normalized.equals("1")) {
            return true;
        }
        throw new IllegalArgumentException("Reserve when returned must be yes or no.");
    }

    private static boolean activeValue(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.startsWith("y") || "true".equals(normalized)
                || "active".equals(normalized)) {
            return true;
        }
        if (normalized.startsWith("n") || "false".equals(normalized) || "inactive".equals(normalized)) {
            return false;
        }
        throw new IllegalArgumentException("Active must be yes or no.");
    }

    private void showSuccess(String message) {
        notice = message == null ? "" : message;
        noticeStyle = TuiStyles.OK_STYLE;
    }

    private void showError(String message) {
        notice = message == null || message.isBlank() ? "Operation failed." : message;
        noticeStyle = TuiStyles.CRIT_STYLE;
    }

    private void clearNotice() {
        notice = "";
        noticeStyle = TuiStyles.HELP;
    }
}
