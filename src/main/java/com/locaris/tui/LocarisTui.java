package com.locaris.tui;

import com.locaris.Config;
import com.locaris.identity.Capability;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatusProvider;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.modules.LocarisApplication;
import com.locaris.modules.NodeBackend;
import com.locaris.tui.screens.AuthScreen;
import com.locaris.tui.screens.CirculationScreen;
import com.locaris.tui.forms.FormEngine;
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
import com.williamcallahan.tui4j.compat.bubbletea.Command;
import com.williamcallahan.tui4j.compat.bubbletea.Message;
import com.williamcallahan.tui4j.compat.bubbletea.Model;
import com.williamcallahan.tui4j.compat.bubbletea.UpdateResult;
import com.williamcallahan.tui4j.compat.bubbles.cursor.Cursor;
import com.williamcallahan.tui4j.compat.bubbles.table.Table;
import com.williamcallahan.tui4j.compat.bubbles.textinput.TextInput;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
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
    public enum PendingAction { NONE, DELETE_PATIENT, DELETE_SHELF, DELETE_FOLDER, DISCARD_FORM }

    final Config config;
    final DashboardCards dashboardCards;
    private final NodeBackend backend;
    final TableBuilder tables;
    private final ShellRenderer renderer;
    private final KeyRouter router;
    private final ScreenContext screenContext;
    SyncStatusProvider syncProvider;

    final AuthScreen authScreen = new AuthScreen();
    Employee user;

    int width = 120;
    int height = 34;
    int screen;
    boolean contentZone;
    boolean queryFocused;
    boolean tableFocused;
    TextInput queryInput;
    final FormEngine forms = new FormEngine();
    PendingAction pendingAction = PendingAction.NONE;
    String pendingShortcut;
    int tableCursor;
    String notice = "";
    Style noticeStyle = TuiStyles.HELP;
    Overlay overlay = Overlay.NONE;
    int missingTab;
    boolean startupKeySeen;
    final Set<String> candidateSelection = new LinkedHashSet<>();
    int extraTableRows;
    boolean compactLayout;
    boolean ultraLayout;

    /**
     * Frontend boundary (front/back split): the TUI is frontend only and
     * runs against whichever per-mode {@link NodeBackend} the node entry
     * point composed (single / decentralized / centralized client) — the
     * same UI code for every architecture. It does not compose backend
     * services itself and never branches on the backend's mode.
     */
    public LocarisTui(NodeBackend backend) {
        this.config = backend.config();
        this.syncProvider = backend.syncProvider();
        this.backend = backend;
        this.screenContext = new ScreenContext(this);
        this.tables = new TableBuilder(this, this.screenContext);
        this.renderer = new ShellRenderer(this, this.screenContext, this.tables);
        this.router = new KeyRouter(this, this.screenContext, this.tables);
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
    List<ScreenDef> visibleScreens() {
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

    int screenIndex(ScreenId id) {
        List<ScreenDef> visible = visibleScreens();
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).id() == id) {
                return i;
            }
        }
        return 0;
    }

    void jumpToScreen(ScreenId id) {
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
        return router.update(message);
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

    void closeOverlay() {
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

    void blurContentInputs() {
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

    void focusContentInput() {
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

    void focusField(int index) {
        forms.focusField(index);
    }

    void setScreen(int next, boolean enterContent) {
        overlay = Overlay.NONE;
        screen = Math.max(0, Math.min(visibleScreens().size() - 1, next));
        if (currentScreenId() == ScreenId.REQUESTS && enterContent) {
            // Entering the menu-item queue refreshes like the q overlay
            // does, so expired holds/promotions are never shown stale.
            // Merely hovering the menu item (enterContent=false) must not
            // refresh: that would expire holds and send notifications from
            // mere menu navigation.
            router.refreshQueueQuietly();
        }
        contentZone = enterContent;
        tableCursor = 0;
        clearForm();
        if (currentScreenId() == ScreenId.CHECKOUT) CirculationScreen.startForm(screenContext, FormKind.CHECKOUT, null);
        if (currentScreenId() == ScreenId.RETURN) CirculationScreen.startForm(screenContext, FormKind.RETURN, null);
        if (currentScreenId() == ScreenId.TRANSFER) CirculationScreen.startForm(screenContext, FormKind.TRANSFER, null);
        queryFocused = currentScreenId() == ScreenId.FIND && contentZone;
        tableFocused = contentZone && currentScreenId() != ScreenId.FIND && forms.kind() == FormKind.NONE;
        if (queryFocused) queryInput.focus(); else queryInput.blur();
        if (!contentZone) blurContentInputs();
    }

    void moveTable(int delta) {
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

    Integer menuIndex(String key) {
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

    void resizeTable() {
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

    String tableView() {
        return tables.tableView();
    }

    String folderDetails(FolderRecord folder) throws IOException {
        return tables.folderDetails(folder);
    }

    int tableHeight() {
        return renderer.tableHeight();
    }

    @Override
    public String view() {
        return renderer.view();
    }

    static String[] values(List<TextInput> inputs) {
        String[] result = new String[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) result[i] = inputs.get(i).value().trim();
        return result;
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
