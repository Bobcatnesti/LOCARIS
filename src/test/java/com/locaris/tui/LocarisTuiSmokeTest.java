package com.locaris.tui;

import com.locaris.Config;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.modules.Storage;
import com.locaris.modules.auth.AuthenticationService;
import com.locaris.sync.SyncStatus;
import com.locaris.sync.SyncStatusProvider;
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
import com.williamcallahan.tui4j.compat.bubbletea.WindowSizeMessage;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.input.key.Key;
import com.williamcallahan.tui4j.compat.bubbletea.input.key.KeyType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocarisTuiSmokeTest {
    @TempDir
    Path dataDir;

    @Test
    void rendersReferenceInspiredAuthenticationShell() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        Config config = new Config();
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies, java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications, java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(config, storage, auth, patients, shelves, archive, circulation, dashboard, employees, policies,
                notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(100, 30));
        String rendered = tui.view();

        assertTrue(rendered.contains("LOCARIS"));
        assertTrue(rendered.contains("SIGN IN"));
        assertTrue(rendered.contains("Ctrl+R"));
        assertTrue(rendered.contains("administrator activation"), rendered);
        assertTrue(rendered.lines().count() == 30, "Sign-in should fill the terminal height.");
        int signInWidth = rendered.lines().map(LocarisTuiSmokeTest::stripAnsi).mapToInt(String::length).max().orElse(0);
        assertTrue(signInWidth == 100, "Sign-in frame width was " + signInWidth + ".");
    }

    @Test
    void spuriousStartupCursorReplyRIsIgnored() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(100, 30));
        // The terminal's cursor-position reply can leak a lone 'R' as the first key event.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'R'})));
        String afterLeak = tui.view();
        String usernameLine = afterLeak.lines()
                .filter(line -> line.contains("›")).findFirst().orElse("");
        assertTrue(stripAnsi(usernameLine).contains("username"),
                "A lone startup 'R' must not be typed into the username field: " + afterLeak);

        // A genuine 'R' typed afterwards still reaches the field.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'R'})));
        assertTrue(!stripAnsi(tui.view()).contains("username"),
                "The second 'R' is real user input and must replace the placeholder.");
    }

    @Test
    void loginFieldsNavigateWithArrowKeys() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        // Down moves to the password field, so the next typing is masked there.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "admin123");
        assertTrue(tui.view().contains("••••••••"),
                "Down should move focus to the password field: " + tui.view());

        // Up moves back to the username field.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        type(tui, "X");
        assertTrue(tui.view().contains("adminX"),
                "Up should move focus back to the username field: " + tui.view());

        // Down past the last field wraps to the first, like Tab.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "Y");
        assertTrue(tui.view().contains("adminXY"),
                "Down from the last field should wrap to the username field: " + tui.view());
    }

    @Test
    void signsInAndOpensFindScreenThroughModelUpdates() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        new EmployeeService(storage).ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        shelves.create("A-01", 50, 60, "admin");
        shelves.create("A-02", 50, 60, "admin");
        patients.create("P-DELETE", "Demo Delete", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies, java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications, java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive, circulation, dashboard, new EmployeeService(storage), policies,
                notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(100, 30));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123ZZZ");
        // Alt+Backspace is a TextInput binding (deleteWordBackward in
        // tui4j's textinput Keys; keyDEL is the type named "backspace")
        // and must reach the password field at sign-in. The typo has no
        // separator, so the word spans the whole field — and in
        // EchoPassword mode TextInput maps deleteWordBackward to
        // deleteBeforeCursor — either way the mistyped password is
        // cleared before retyping. If the auth Alt guard swallowed this
        // key, the retyped password would merely append and Enter below
        // would fail to sign in.
        tui.update(new KeyPressMessage(new Key(KeyType.keyDEL, true)));
        type(tui, "admin123");
        // Alt+Q at sign-in is a shortcut key, not typed text: it must not
        // append 'q' to the password, or this Enter would fail to sign in.
        pressAltRune(tui, 'q');
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        String rendered = tui.view();
        assertTrue(rendered.contains("FIND FOLDER"));
        String header = rendered.substring(0, rendered.indexOf("TOTAL PATIENTS"));
        assertTrue(header.lines().anyMatch(line -> stripAnsi(line).contains("LOCARIS")
                && stripAnsi(line).contains("node unknown-node")));
        assertTrue(header.lines().noneMatch(line -> line.strip().equals("node")));
        assertTrue(rendered.contains("TOTAL PATIENTS"));
        assertTrue(rendered.contains("MENU"));
        assertTrue(rendered.lines().count() == 30, "The application view should fill the terminal height, was "
                + rendered.lines().count() + ".");
        int appWidth = rendered.lines().map(LocarisTuiSmokeTest::stripAnsi).mapToInt(String::length).max().orElse(0);
        assertTrue(appWidth == 100, "Application frame width was " + appWidth + ".");
        assertTrue(rendered.lines().anyMatch(line -> line.contains("1 Find folder") && line.contains("2 Check out")));
        var oversized = rendered.lines().map(LocarisTuiSmokeTest::stripAnsi).filter(line -> line.length() > 100).toList();
        assertTrue(oversized.isEmpty(), () -> "Oversized lines: " + oversized);

        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRight)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        assertTrue(tui.view().contains("CHECK OUT"));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "Borrower A");
        assertTrue(tui.view().contains("Borrower A"));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        type(tui, "F-00001");
        assertTrue(tui.view().contains("F-00001"));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        assertTrue(tui.view().contains("CHECK OUT"),
                "Up from the first field wraps to the last field instead of stranding the form in the menu zone.");
        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        assertTrue(tui.view().contains("FIND FOLDER"));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'6'})));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(tui.view().contains("A-02"), "Down should select the next shelf row before Enter opens it.");

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'}, true)));
        assertTrue(tui.view().contains("ADD PATIENT AND FOLDER"), "The active patient form should have its own panel title.");

        type(tui, "P-ROLLBACK");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "2020-01-01");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "Rollback Sample");
        for (int i = 0; i < 3; i++) tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "F-ROLLBACK");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "NO-SHELF");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(patients.findByNumber("P-ROLLBACK").isEmpty(),
                "A failed folder creation should roll back the new patient.");

        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        assertTrue(tui.view().contains("PATIENTS"));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'d'})));
        assertTrue(tui.view().contains("Delete this patient?"), "Deletion should require confirmation.");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'})));
        assertTrue(patients.findByNumber("P-DELETE").isPresent(), "Cancel should preserve the patient.");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'d'})));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'y'})));
        assertTrue(patients.findByNumber("P-DELETE").isEmpty(), "Confirmed deletion should remove the patient.");
    }

    @Test
    void adminCreatesAndVerifiesDoctorFromEmployeesScreen() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies, java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications, java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'0'})));
        assertTrue(tui.view().contains("EMPLOYEES"));
        assertTrue(tui.view().contains("admin"));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'})));
        assertTrue(tui.view().contains("ADD EMPLOYEE"));

        String[] values = {"dr.cruz", "Dr. Cruz", "Doctor", "H-9001", "Ward A",
                "Mon-Fri 08:00-17:00", "doctor123", "recover123"};
        for (int i = 0; i < values.length; i++) {
            type(tui, values[i]);
            tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        }

        assertTrue(employees.findByUsername("dr.cruz").isPresent(), "The admin-created doctor should be saved.");
        assertTrue(employees.findByUsername("dr.cruz").orElseThrow().verified());
        assertTrue(tui.view().contains("dr.cruz"), "The employee table should list the new account.");
    }

    @Test
    void tableGrowsIntoLeftoverSpaceOnTallTerminal() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        var patient = patients.findByNumber("P-1").orElseThrow();
        for (int i = 1; i <= 30; i++) {
            archive.create(patient.id(), String.format("F-%03d", i), "A-01", "admin");
        }
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 40));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        String view = tui.view();
        assertEquals(40, view.lines().count(), "Tall view should fill the terminal height exactly.");
        long patientMentions = view.lines().filter(line -> line.contains("Demo Patient")).count();
        // Each visible folder row mentions the patient once, plus the
        // "Selected ..." detail line. The grown table must show at least
        // 7 folder rows (8 mentions) instead of leaving blank panel space;
        // the header profile line (tall layouts) takes one chrome row.
        assertTrue(patientMentions >= 8,
                "Table should grow into leftover space and show more rows, mentions=" + patientMentions);
    }

    @Test
    void contentPanelStretchesToFooterWithoutFillerGap() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 40));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        List<String> lines = tui.view().lines().toList();
        assertEquals(40, lines.size(), "Tall view should still fill the terminal height exactly.");
        int helpIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("Alt+N patient")) helpIndex = i;
        }
        assertTrue(helpIndex > 1, "Footer help line should be present.");
        int footerTop = helpIndex - 1;
        int contentBottom = -1;
        for (int i = footerTop - 1; i >= 0; i--) {
            if (lines.get(i).strip().startsWith("└")) {
                contentBottom = i;
                break;
            }
        }
        assertTrue(contentBottom >= 0, "Content panel bottom border should be present.");
        assertEquals(2, footerTop - contentBottom,
                "Only the single blank separator should sit between the content panel and the footer.");
    }

    @Test
    void findFolderRowHighlightFollowsTableFocus() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        archive.create(patient.id(), "F-1", "A-01", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        String selectedCode = TuiStyles.openingCode(TuiStyles.SELECTED);
        java.util.function.Supplier<String> folderLine = () -> tui.view().lines()
                .filter(line -> line.contains("F-1")).findFirst().orElse("");

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(folderLine.get().contains("F-1"), "Folder row should render at the menu.");
        if (!selectedCode.isEmpty()) {
            assertTrue(!folderLine.get().contains(selectedCode),
                    "Row must not be highlighted while the menu has focus.");
        }

        // Into the search box: the table is still unfocused, so no highlight.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        if (!selectedCode.isEmpty()) {
            assertTrue(!folderLine.get().contains(selectedCode),
                    "Row must not be highlighted while the search box has focus.");
        }

        // Into the table: the cursor row highlights.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        if (!selectedCode.isEmpty()) {
            assertTrue(folderLine.get().contains(selectedCode),
                    "Row should be highlighted while the table has focus.");
        }

        // Back up to the menu: the highlight clears again.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        if (!selectedCode.isEmpty()) {
            assertTrue(!folderLine.get().contains(selectedCode),
                    "Row must lose its highlight after returning to the menu.");
        }
    }

    @Test
    void findViewFindsScannedFolderNumber() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        archive.create(patient.id(), "F-1", "A-01", "admin");
        archive.create(patient.id(), "F-2", "A-01", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies, java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications, java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        String wide = stripAnsi(tui.view());
        var oversizedWide = wide.lines().filter(line -> line.length() > 120).toList();
        assertTrue(oversizedWide.isEmpty(), () -> "Oversized lines at 120x34: " + oversizedWide);

        // At 80 columns the column minimums must not push any line past 80.
        tui.update(new WindowSizeMessage(80, 24));
        String narrow = stripAnsi(tui.view());
        var oversizedNarrow = narrow.lines().filter(line -> line.length() > 80).toList();
        assertTrue(oversizedNarrow.isEmpty(), () -> "Oversized lines at 80x24: " + oversizedNarrow);

        tui.update(new WindowSizeMessage(120, 34));
        // Lowercase with an internal space, as a scanner might deliver it:
        // only the whitespace-stripped, upper-cased match can find F-1.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "f- 1");
        String scanned = stripAnsi(tui.view());
        assertTrue(!scanned.contains("No folders to display."),
                "Scanned query should match F-1 via scan normalization: " + scanned);
        assertTrue(scanned.lines().anyMatch(line -> line.contains("F-1")),
                "Scanned query should leave the F-1 row visible: " + scanned);
        assertTrue(!scanned.contains("F-2"),
                "Scanned query should filter out the other folder: " + scanned);

        // The displayed status label (with a space) must also find the
        // ON_SHELF folders: clear the scanned query, then search by label.
        for (int i = 0; i < "f- 1".length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "on shelf");
        String byStatus = stripAnsi(tui.view());
        assertTrue(!byStatus.contains("No folders to display."),
                "Status-label query should match the ON_SHELF folders: " + byStatus);
        assertTrue(byStatus.lines().anyMatch(line -> line.contains("F-1")),
                "Status-label query should leave the F-1 row visible: " + byStatus);
    }

    @Test
    void focusedInputCursorBlinks() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, new EmployeeService(storage), policies, notifications, missing,
                requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        java.util.function.Supplier<String> usernameLine = () -> tui.view().lines()
                .filter(line -> line.contains("admin")).findFirst().orElse("");
        boolean color = !TuiStyles.openingCode(TuiStyles.KEY).isEmpty();
        if (color) {
            assertTrue(usernameLine.get().contains("\u001B[7;"),
                    "Cursor should start visible (reverse-video): " + usernameLine.get());
        }

        // Drive the blink loop the way the Program runtime does: deliver the
        // initial blink message, execute the returned command (about 530ms),
        // feed the tick back, and expect the cursor to toggle off, then on.
        var result = tui.update(com.williamcallahan.tui4j.compat.bubbles.cursor.Cursor.blink());
        var command = result.command();
        assertNotNull(command, "Initial blink should schedule the blink loop.");
        command = deliverBlink(tui, command.execute());
        assertNotNull(command, "Blink loop should sustain itself after tick 1.");
        if (color) {
            assertTrue(!usernameLine.get().contains("\u001B[7;"),
                    "Cursor should be hidden after the first blink tick: " + usernameLine.get());
        }
        command = deliverBlink(tui, command.execute());
        assertNotNull(command, "Blink loop should sustain itself after tick 2.");
        if (color) {
            assertTrue(usernameLine.get().contains("\u001B[7;"),
                    "Cursor should be visible again after the second blink tick: " + usernameLine.get());
        }
        // Moving focus with Tab restarts the blink loop for the new field:
        // the Tab update itself should carry the password field's blink command.
        var tabResult = tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        assertNotNull(tabResult.command(),
                "Focus change should restart the blink loop for the password field.");
        var passwordCommand = deliverBlink(tui, tabResult.command().execute());
        assertNotNull(passwordCommand, "Password field blink loop should sustain itself.");
        if (color) {
            String passwordLine = tui.view().lines()
                    .filter(line -> line.contains("password")).findFirst().orElse("");
            assertTrue(!passwordLine.contains("\u001B[7;"),
                    "Password cursor should be hidden after its first blink tick: " + passwordLine);
        }
        assertTrue(!usernameLine.get().isEmpty(),
                "The username line must actually be rendered for the cursor checks.");
        assertTrue(!stripAnsi(usernameLine.get()).contains("|"),
                "No literal pipe character should be drawn: " + usernameLine.get());
    }

    /** Unwraps BatchMessage like the Program runtime; returns the last command. */
    private static com.williamcallahan.tui4j.compat.bubbletea.Command deliverBlink(
            LocarisTui tui, com.williamcallahan.tui4j.compat.bubbletea.Message message) {
        if (message instanceof com.williamcallahan.tui4j.compat.bubbletea.BatchMessage batch) {
            com.williamcallahan.tui4j.compat.bubbletea.Command last = null;
            for (var child : batch.commands()) {
                if (child != null) {
                    var next = deliverBlink(tui, child.execute());
                    if (next != null) last = next;
                }
            }
            return last;
        }
        return tui.update(message).command();
    }

    @Test
    void altQLogoutClearsFindSearch() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        type(tui, "F-9");
        String searchLine = tui.view().lines()
                .filter(line -> stripAnsi(line).contains("Search")).findFirst().orElse("");
        assertTrue(stripAnsi(searchLine).contains("F-9"),
                "Search text should be present before logout: " + searchLine);

        // Plain q typed in the focused search box is text, not the queue shortcut.
        type(tui, "q");
        String searchWithQ = tui.view().lines()
                .filter(line -> stripAnsi(line).contains("Search")).findFirst().orElse("");
        assertTrue(stripAnsi(searchWithQ).contains("F-9q"),
                "Plain q in the search box should be typed as text: " + searchWithQ);
        assertTrue(tui.view().contains("FIND FOLDER"), tui.view());

        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        // Alt+Q logs out (plain q would open the request queue here).
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        assertTrue(tui.view().contains("SIGN IN"), tui.view());

        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        String clearedLine = tui.view().lines()
                .filter(line -> stripAnsi(line).contains("Search")).findFirst().orElse("");
        assertTrue(stripAnsi(clearedLine).contains("folder/barcode, patient"),
                "Search placeholder should be back after re-login: " + clearedLine);
        assertTrue(!stripAnsi(clearedLine).contains("F-9"),
                "Previous user's search text must not survive logout: " + clearedLine);
    }

    @Test
    void nonAdminCannotOpenEmployeeForm() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK, "H-31", "Front desk", "",
                "clerk1234", "recover123");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "clerk.one");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "clerk1234");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        // Phase 2: Employees is absent from a Clerk's menu entirely, so
        // digit 0 (its old admin-only jump) is a no-op on Find folder.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'0'})));
        String afterZero = tui.view();
        assertTrue(!afterZero.contains("Administrator access is required"), afterZero);
        assertTrue(!afterZero.contains("Employees"),
                "Clerk workspace must not advertise an Employees screen: " + afterZero);
        assertTrue(afterZero.contains("FIND FOLDER"), afterZero);

        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        String afterEnter = tui.view();
        assertTrue(!afterEnter.contains("Edit / verify employee"),
                "Non-admin must not open the employee edit form: " + afterEnter);
    }

    @Test
    void patientEditFailureLeavesPatientRecordUnchanged() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Original Name", LocalDate.of(1990, 1, 1), "", "", "admin");
        patients.create("P-2", "Second Patient", null, "", "", "admin");
        var first = patients.findByNumber("P-1").orElseThrow();
        var second = patients.findByNumber("P-2").orElseThrow();
        archive.create(first.id(), "F-1", "A-01", "admin");
        archive.create(second.id(), "F-2", "A-01", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'9'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // edit first patient (alphabetical)

        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> DOB
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Full name
        for (int i = 0; i < "Original Name".length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "Changed Name");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Phone
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Notes
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Folder no.
        for (int i = 0; i < 3; i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "F-2"); // duplicate of P-2's folder: folder update must fail first
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Shelf
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Slot
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // submit

        assertTrue(tui.view().contains("already exists"), tui.view());
        assertEquals("Original Name",
                patients.findByNumber("P-1").orElseThrow().fullName(),
                "Patient record must be untouched when the folder change fails.");
    }

    @Test
    void patientEditWithFutureDobLeavesPatientAndFolderUnchanged() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Original Name", LocalDate.of(1990, 1, 1), "", "", "admin");
        var first = patients.findByNumber("P-1").orElseThrow();
        archive.create(first.id(), "F-1", "A-01", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'9'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // edit first patient

        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> DOB
        for (int i = 0; i < "1990-01-01".length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "2999-01-01"); // future DOB: patients.update would reject this
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Full name
        for (int i = 0; i < "Original Name".length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "Changed Name");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Phone
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Notes
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Folder no.
        for (int i = 0; i < 3; i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        }
        type(tui, "F-99"); // unique new folder number: folder update alone would succeed
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Shelf
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> Slot
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // submit

        assertTrue(tui.view().contains("Date of birth cannot be in the future"), tui.view());
        var stored = patients.findByNumber("P-1").orElseThrow();
        assertEquals("Original Name", stored.fullName(),
                "Patient name must be unchanged when the future DOB is rejected.");
        assertEquals(LocalDate.of(1990, 1, 1), stored.dateOfBirth(),
                "Patient DOB must be unchanged when the future DOB is rejected.");
        assertTrue(archive.findByNumber("F-1").isPresent(),
                "Folder number must be unchanged when the future DOB is rejected.");
        assertTrue(archive.findByNumber("F-99").isEmpty(),
                "Folder must not be renumbered when the future DOB is rejected.");
    }

    @Test
    void altShortcutGuardsFormsAndPrompts() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // Dirty checkout form + Alt+Q: prompt instead of discarding.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'2'})));
        type(tui, "F-1");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        String promptView = tui.view();
        assertTrue(promptView.contains("Discard form changes?"), promptView);
        assertTrue(!promptView.contains("REQUEST QUEUE"), promptView);

        // Keeping the form leaves the typed value intact.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'})));
        String keptView = tui.view();
        assertTrue(keptView.contains("CHECK OUT"), keptView);
        assertTrue(keptView.contains("F-1"), keptView);

        // Asking again and confirming discards the form and logs out (Alt+Q).
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'y'})));
        String afterConfirm = tui.view();
        assertTrue(afterConfirm.contains("SIGN IN"),
                "Confirming the discard for Alt+Q should log out: " + afterConfirm);
        assertTrue(!afterConfirm.contains("CHECK OUT"),
                "The discarded checkout form must not stay rendered: " + afterConfirm);

        // Sign back in for the delete-confirmation segment.
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // During a delete confirmation, Alt+Q cancels the prompt and logs out.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'9'})));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'d'})));
        assertTrue(tui.view().contains("Delete this patient?"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        String afterAlt = tui.view();
        assertTrue(afterAlt.contains("SIGN IN"), afterAlt);
        assertTrue(!afterAlt.contains("Delete this patient?"), afterAlt);
        assertTrue(!afterAlt.contains("REQUEST QUEUE"), afterAlt);
    }

    @Test
    void gatedAltShortcutsAreSwallowedWithoutDiscardPrompt() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR, "H-41", "Ward A",
                "Mon-Fri", "doctor123", "recover123");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "dr.who");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "doctor123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // Dirty checkout form, then Alt+N / Alt+P (not registered for
        // doctors): swallowed whole — no discard prompt, form kept.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'2'})));
        type(tui, "F-1");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'}, true)));
        String afterAltN = tui.view();
        assertTrue(afterAltN.contains("CHECK OUT"),
                "Gated Alt+N must leave the dirty checkout form untouched: " + afterAltN);
        assertTrue(!afterAltN.contains("Discard form changes?"), afterAltN);
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'p'}, true)));
        String afterAltP = tui.view();
        assertTrue(afterAltP.contains("CHECK OUT"),
                "Gated Alt+P must leave the dirty checkout form untouched: " + afterAltP);
        assertTrue(!afterAltP.contains("Discard form changes?"), afterAltP);

        // Positive control: Alt+I (allowed for doctors) still prompts to
        // discard the dirty form, and confirming lands on the inbox.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'i'}, true)));
        assertTrue(tui.view().contains("Discard form changes?"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'y'})));
        String inbox = tui.view();
        assertTrue(inbox.contains("NOTIFICATION INBOX"), inbox);
        assertTrue(!inbox.contains("CHECK OUT"),
                "Discarded checkout form must not stay rendered: " + inbox);
    }

    @Test
    void roleWorkspacesHideForbiddenScreensShortcutsAndCards() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR, "H-51", "Ward A",
                "Mon-Fri", "doctor123", "recover123");
        employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK, "H-52", "Records", "",
                "clerk1234", "recover123");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);
        tui.update(new WindowSizeMessage(120, 34));

        // Doctor: clinical workspace only (Find..Request queue, Logs).
        loginAs(tui, "dr.who", "doctor123");
        String doctor = stripAnsi(tui.view());
        assertTrue(doctor.contains("1 Find folder"), doctor);
        assertTrue(doctor.contains("5 Request queue"), doctor);
        assertTrue(doctor.contains("6 Logs"), doctor);
        assertTrue(!doctor.contains("Shelf capacity"), doctor);
        assertTrue(!doctor.contains("Patients"), doctor);
        assertTrue(!doctor.contains("Employees"), doctor);
        assertTrue(!doctor.contains("TOTAL PATIENTS"), doctor);
        assertTrue(!doctor.contains("ARCHIVE READY"), doctor);
        assertTrue(doctor.contains("MY BORROWED"), doctor);
        assertTrue(doctor.contains("RESERVED FOR ME"), doctor);
        assertTrue(doctor.contains("c check out"), doctor);
        assertTrue(!doctor.contains("a archive"), doctor);
        assertTrue(!doctor.contains("d delete"), doctor);
        assertTrue(!doctor.contains("Alt+P"), doctor);
        assertTrue(!doctor.contains("Alt+A"), doctor);
        assertTrue(!doctor.contains("Alt+N"), doctor);
        assertTrue(!doctor.contains("Alt+M"), doctor);
        assertTrue(doctor.contains("Alt+I inbox"), doctor);
        // Digit 6 is Logs for a doctor; digit 7 and Alt+M do not exist.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'6'})));
        assertTrue(stripAnsi(tui.view()).contains("No logs recorded yet."), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'7'})));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'m'}, true)));
        String doctorKeys = stripAnsi(tui.view());
        assertTrue(doctorKeys.contains("No logs recorded yet."),
                "Forbidden digit/Alt keys must be no-ops for a doctor: " + doctorKeys);
        assertTrue(!doctorKeys.contains("AWAITING CONFIRMATION"), doctorKeys);
        logout(tui);

        // Clerk: records-day-to-day workspace, no Archive/Employees/Policies.
        loginAs(tui, "clerk.one", "clerk1234");
        String clerk = stripAnsi(tui.view());
        assertTrue(clerk.contains("6 Shelf capacity"), clerk);
        assertTrue(clerk.contains("7 Logs"), clerk);
        assertTrue(clerk.contains("8 Patients"), clerk);
        assertTrue(!clerk.contains("Employees"), clerk);
        assertTrue(!clerk.contains("ARCHIVE READY"), clerk);
        assertTrue(clerk.contains("TOTAL PATIENTS"), clerk);
        assertTrue(clerk.contains("UNREAD"), clerk);
        assertTrue(clerk.contains("Alt+N patient"), clerk);
        assertTrue(clerk.contains("Alt+M missing"), clerk);
        assertTrue(!clerk.contains("Alt+P"), clerk);
        assertTrue(!clerk.contains("Alt+A"), clerk);
        assertTrue(!clerk.contains("a archive"), clerk);
        logout(tui);

        // Administrator: the full ten-item workspace is unchanged.
        loginAs(tui, "admin", "admin123");
        String adminView = stripAnsi(tui.view());
        assertTrue(adminView.contains("0 Employees"), adminView);
        assertTrue(adminView.contains("9 Patients"), adminView);
        assertTrue(adminView.contains("8 Logs"), adminView);
        assertTrue(adminView.contains("ARCHIVE READY"), adminView);
        assertTrue(adminView.contains("TOTAL PATIENTS"), adminView);
        assertTrue(adminView.contains("Alt+P policy"), adminView);
        assertTrue(adminView.contains("Alt+A archive"), adminView);
        assertTrue(adminView.contains("a archive"), adminView);
        assertTrue(adminView.contains("d delete"), adminView);
    }

    @Test
    void syncScreenSlotAppearsOnlyForSyncCapableRoles() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR, "H-61", "Ward A",
                "Mon-Fri", "doctor123", "recover123");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);
        boolean[] synced = {false};
        boolean[] resolvedOurs = {false};
        tui.setSyncStatusProvider(new SyncStatusProvider() {
            @Override
            public SyncStatus status() {
                return new SyncStatus("decentralized", "node-1", true, "file:///tmp/bare.git",
                        "merge conflict", Instant.EPOCH, true, "records/employees.json",
                        java.util.List.of("records/employees.json"));
            }

            @Override
            public void syncNow() {
                synced[0] = true;
            }

            @Override
            public void resolveConflict(String file, boolean takeTheirs) {
                if (!takeTheirs && "records/employees.json".equals(file)) {
                    resolvedOurs[0] = true;
                }
            }
        });
        tui.update(new WindowSizeMessage(120, 34));

        // Doctor: no Sync item, Alt+Y is a no-op.
        loginAs(tui, "dr.who", "doctor123");
        String doctor = stripAnsi(tui.view());
        assertTrue(!doctor.contains("Sync status"), doctor);
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'y'}, true)));
        assertTrue(stripAnsi(tui.view()).contains("FIND FOLDER"), tui.view());
        logout(tui);

        // Administrator: Y Sync status in the menu, Alt+Y opens it, s syncs.
        loginAs(tui, "admin", "admin123");
        assertTrue(stripAnsi(tui.view()).contains("Y Sync status"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'y'}, true)));
        String syncView = stripAnsi(tui.view());
        assertTrue(syncView.contains("SYNC STATUS"), syncView);
        assertTrue(syncView.contains("file:///tmp/bare.git"), syncView);
        assertTrue(syncView.contains("s sync now"), syncView);
        assertTrue(syncView.contains("records/employees.json"), syncView);
        assertTrue(syncView.contains("o keep ours"), syncView);
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'o'})));
        assertTrue(resolvedOurs[0], "Admin pressing o must resolve the selected conflict to ours");
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'s'})));
        assertTrue(synced[0], "Admin pressing s on the Sync screen must run syncNow");
    }

    private static void loginAs(LocarisTui tui, String username, String password) {
        type(tui, username);
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, password);
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
    }

    private static void logout(LocarisTui tui) {
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
    }

    @Test
    void altQLogsOutToLoginInsteadOfQuitting() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(tui.view().contains("FIND FOLDER"), tui.view());

        // Alt+Q returns to the sign-in screen instead of exiting the program.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        assertTrue(tui.view().contains("SIGN IN"), tui.view());

        // Signing back in works, and Alt+Q logs out from an overlay too.
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(tui.view().contains("FIND FOLDER"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'i'}, true)));
        assertTrue(tui.view().contains("NOTIFICATION INBOX"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        assertTrue(tui.view().contains("SIGN IN"), tui.view());
    }

    @Test
    void requestQueueOpensFromMenuDigit5() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // Menu item 5 is the request queue (it replaced the old Overdue screen;
        // plain q still opens the same queue as an overlay).
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'5'})));
        String queueView = tui.view();
        assertTrue(queueView.contains("REQUEST QUEUE"), queueView);
        assertTrue(queueView.contains("Active requests"), queueView);
        assertTrue(queueView.contains("5 Request queue"), queueView);

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'})));
        assertTrue(tui.view().contains("New folder request"), tui.view());
    }

    @Test
    void requestQueueScreenRefreshesHoldsOnEntry() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        Employee doctor = employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR, "H-77", "Ward A",
                "Mon-Fri", "doctor123", "recover123");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        archive.create(patient.id(), "F-1", "A-01", "admin");
        var clock = new com.locaris.acceptance.MutableClock(java.time.Instant.parse("2026-12-10T09:00:00Z"));
        PolicyService policies = new PolicyService(storage, clock);
        NotificationService notifications = new NotificationService(storage, clock);
        MissingService missing = new MissingService(storage, archive, notifications, policies, clock);
        RequestService requests = new RequestService(storage, archive, policies, notifications, clock);
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);

        circulation.checkout("F-1", doctor.displayName(), "Ward A", "", LocalDate.now().plusDays(3), "admin");
        var request = requests.create(doctor, "F-1", "", "Routine", true, "", "");
        circulation.returnFolder("F-1", doctor.displayName(), "admin");
        assertEquals(com.locaris.models.RequestStatus.RESERVED,
                requests.findById(request.id()).orElseThrow().status());
        // Move past the 24-hour hold without refreshing: the stored queue
        // state is now stale until something calls refresh().
        clock.advance(java.time.Duration.ofHours(25));

        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);
        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // Hovering menu item 5 (Right x4, still in the menu zone) must NOT
        // refresh: mere navigation should not expire holds or send notices.
        for (int i = 0; i < 4; i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.KeyRight)));
        }
        assertEquals(com.locaris.models.RequestStatus.RESERVED,
                requests.findById(request.id()).orElseThrow().status(),
                "Hovering the queue menu item must not refresh the queue.");

        // Entering the screen (Down) refreshes: the expired hold is gone
        // instead of being displayed as RESERVED.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        String queueView = tui.view();
        assertTrue(queueView.contains("REQUEST QUEUE"), queueView);
        assertTrue(queueView.contains("No active requests"), queueView);
    }

    @Test
    void footerHintsColorShortcutKeysAccent() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        String footerLine = tui.view().lines()
                .filter(line -> line.contains("Alt+N")).findFirst().orElse("");
        assertTrue(stripAnsi(footerLine).contains("Alt+N patient"), footerLine);
        String accentCode = TuiStyles.openingCode(TuiStyles.KEY);
        String dimCode = TuiStyles.openingCode(TuiStyles.HELP);
        if (!accentCode.isEmpty()) {
            assertTrue(footerLine.contains(accentCode + "Alt+N"),
                    "Alt+N shortcut should be accent-colored: " + footerLine);
            assertTrue(footerLine.contains(accentCode + "Alt+A"),
                    "Alt+A shortcut should be accent-colored: " + footerLine);
            assertTrue(footerLine.contains(accentCode + "q"),
                    "q shortcut should be accent-colored: " + footerLine);
            assertTrue(footerLine.contains(dimCode + " patient"),
                    "Hint descriptions should stay dim: " + footerLine);
        }
    }

    @Test
    void enteredTextStaysReadableAfterTabAndFieldChange() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        String normalCode = TuiStyles.openingCode(
                com.williamcallahan.tui4j.compat.lipgloss.Style.newStyle().foreground(TuiStyles.FG));
        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        // Tab moves focus to the password field; the typed username must stay
        // in the normal foreground, not fade to placeholder gray.
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        String usernameLine = tui.view().lines()
                .filter(line -> line.contains("admin")).findFirst().orElse("");
        assertTrue(!usernameLine.contains("username"),
                "Typed username should replace the placeholder: " + usernameLine);
        if (!normalCode.isEmpty()) {
            assertTrue(usernameLine.contains(normalCode),
                    "Unfocused username text must stay in the normal foreground: " + usernameLine);
        }

        // Same for form fields: sign in, open the employee edit form, move down.
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'0'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        String fullNameLine = tui.view().lines()
                .filter(line -> line.contains("Full name")).findFirst().orElse("");
        assertTrue(fullNameLine.contains("Records Administrator"), fullNameLine);
        if (!normalCode.isEmpty()) {
            assertTrue(fullNameLine.contains(normalCode),
                    "Unfocused form text must stay in the normal foreground: " + fullNameLine);
        }
    }

    @Test
    void employeeFormFieldLosesHighlightWhenReturningToMenu() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'0'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        assertTrue(tui.view().contains("Edit / verify employee"), tui.view());

        String accentCode = TuiStyles.openingCode(
                com.williamcallahan.tui4j.compat.lipgloss.Style.newStyle().foreground(TuiStyles.ACCENT));
        String dimCode = TuiStyles.openingCode(
                com.williamcallahan.tui4j.compat.lipgloss.Style.newStyle().foreground(TuiStyles.DIM));
        java.util.function.Function<String, String> fullNameLine = view -> view.lines()
                .filter(line -> line.contains("Full name")).findFirst().orElse("");
        if (!accentCode.isEmpty()) {
            assertTrue(fullNameLine.apply(tui.view()).contains(accentCode),
                    "Full name should start out highlighted while the form is focused.");
        }

        // Up from the first field returns focus to the menu.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyUp)));
        String afterUp = tui.view();
        assertTrue(afterUp.contains("MENU"), afterUp);
        if (!accentCode.isEmpty()) {
            String line = fullNameLine.apply(afterUp);
            assertTrue(!line.contains(accentCode),
                    "Full name must lose its highlight after returning to the menu: " + line);
            assertTrue(line.contains(dimCode),
                    "Full name should be dimmed after returning to the menu: " + line);
        }

        // Re-entering the form restores the field highlight.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
        if (!accentCode.isEmpty()) {
            assertTrue(fullNameLine.apply(tui.view()).contains(accentCode),
                    "Full name should be highlighted again after re-entering the form.");
        }
    }

    @Test
    void adminEditsOperationalPoliciesFromKeyboardShortcut() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        PolicyService policies = new PolicyService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves,
                java.time.Clock.systemDefaultZone(), policies);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        var patient = patients.findByNumber("P-1").orElseThrow();
        FolderRecord folder = archive.create(patient.id(), "F-OLD", "A-01", "admin");
        replaceFolder(storage, folder.withState(false, "", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now().minusMonths(7)));
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies, java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications, java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // The 7-month inactive folder is a candidate under the default 6 months.
        pressAltRune(tui, 'a');
        assertTrue(tui.view().contains("F-OLD"),
                "7-month inactive folder should be a candidate under the default 6 months: " + tui.view());
        pressKey(tui, KeyType.keyESC);

        pressAltRune(tui, 'p');
        assertTrue(tui.view().contains("OPERATIONAL POLICIES"));

        for (int i = 0; i < 3; i++) {
            pressKey(tui, KeyType.keyCR); // -> archive inactive months field
        }
        pressKey(tui, KeyType.keyBS);
        type(tui, "12");
        for (int i = 0; i < 6; i++) {
            pressKey(tui, KeyType.keyCR); // remaining fields, then submit
        }

        assertEquals(12, policies.load().archiveInactiveMonths());
        String renderedPolicy = tui.view();
        assertTrue(renderedPolicy.contains("Operational policies updated."), renderedPolicy);

        // Raising the threshold must refresh the candidates table (no stale row).
        pressAltRune(tui, 'a');
        String candidates = stripAnsi(tui.view());
        assertTrue(!candidates.contains("F-OLD"),
                "Raising the inactivity threshold must refresh the candidates table, not show the stale row:\n" + candidates);
        assertTrue(candidates.contains("No folders meet the archive inactivity rule"), candidates);
    }

    @Test
    void missingDashboardAndInboxOpenFromShortcuts() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        FolderRecord folder = archive.create(patient.id(), "F-1", "A-01", admin.username());
        circulation.checkout(folder.folderNumber(), "Dr. Demo", "Ward A", "",
                LocalDate.now().minusDays(4), admin.username());
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'m'}, true)));
        String missingView = tui.view();
        assertTrue(missingView.contains("Awaiting confirmation"), missingView);
        assertTrue(missingView.contains("Missing"), missingView);
        assertTrue(missingView.contains("F-1"),
                "The overdue folder itself must be listed, not only the tab headings: " + missingView);

        // Digit tab switching works from the empty Missing tab back to Awaiting.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'2'})));
        assertTrue(tui.view().contains("No folders are marked missing."), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'1'})));
        assertTrue(tui.view().contains("F-1"),
                "Pressing 1 on the empty Missing tab must switch back to Awaiting: " + tui.view());

        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'i'}, true)));
        assertTrue(tui.view().contains("NOTIFICATION INBOX"));
    }

    @Test
    void requestQueueOpensFromQShortcutAndShowsRequestForm() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        Employee doctor = employees.create(admin, "dr.who", "Dr. Who", Roles.DOCTOR, "H-77", "Ward A",
                "Mon-Fri", "doctor123", "recover123");
        // Shelf code collides with a capacity label; with two folders on a
        // cramped-at-1/full-at-2 shelf its real status is FULL.
        shelves.create("AVAILABLE", 1, 2, admin.username());
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        archive.create(patient.id(), "F-1", "AVAILABLE", admin.username());
        archive.create(patient.id(), "F-2", "AVAILABLE", admin.username());
        // Extra shelves for the scrolled-coloring segment below. views()
        // sorts by code, so the overall order is AVAILABLE (FULL), then
        // SH01 (AVAILABLE), SH02 (FULL), ... Odd SH numbers stay empty;
        // even ones carry two folders on a cramped-at-1/full-at-2 shelf.
        for (int n = 1; n <= 15; n++) {
            boolean full = n % 2 == 0;
            String code = String.format("SH%02d", n);
            shelves.create(code, full ? 1 : 50, full ? 2 : 60, admin.username());
            if (full) {
                archive.create(patient.id(), "F-" + code + "A", code, admin.username());
                archive.create(patient.id(), "F-" + code + "B", code, admin.username());
            }
        }
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        circulation.checkout("F-1", doctor.displayName(), "Ward A", "", LocalDate.now().plusDays(3), "admin");
        requests.create(doctor, "F-1", "", "Routine", true, "", "");
        circulation.returnFolder("F-1", doctor.displayName(), "admin");
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        // F-1 came back with an active reservation: the selected detail
        // line must say Reserved, like the table row does.
        String selectedLine = tui.view().lines().map(LocarisTuiSmokeTest::stripAnsi)
                .filter(line -> line.contains("Selected")).findFirst().orElse("");
        assertTrue(selectedLine.contains("F-1") && selectedLine.contains("Reserved"),
                "Detail line should mirror the table's Reserved label: " + selectedLine);

        // The shelf row is colored by its actual FULL status, not by the
        // AVAILABLE word in its shelf code. Unfocus first: while the table
        // is focused the selected row keeps its solid highlight instead.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'6'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        String shelfView = tui.view();
        String shelfLine = shelfView.lines()
                .filter(line -> stripAnsi(line).contains("AVAILABLE") && stripAnsi(line).contains("FULL"))
                .findFirst().orElse("");
        assertTrue(!shelfLine.isEmpty(), "Shelf row should render: " + stripAnsi(shelfView));
        String critCode = TuiStyles.openingCode(TuiStyles.CRIT_STYLE);
        String okCode = TuiStyles.openingCode(TuiStyles.OK_STYLE);
        if (!critCode.isEmpty()) {
            assertTrue(shelfLine.contains(critCode + "FULL"),
                    "Trailing FULL status should be colored critical: " + shelfLine);
            assertTrue(!shelfLine.contains(okCode + "AVAILABLE"),
                    "Shelf code AVAILABLE must not be colored as an available status: " + shelfLine);
        }

        // Scrolled shelf coloring (N2): move down until the viewport start
        // is an odd row index (an even shift of this alternating pattern
        // would coincidentally match the wrong statuses), then unfocus the
        // table so the cursor row is colored like every other row.
        List<String> extraShelfCodes = new java.util.ArrayList<>();
        for (int n = 1; n <= 15; n++) {
            extraShelfCodes.add(String.format("SH%02d", n));
        }
        boolean scrolledToOddStart = false;
        for (int cursor = 1; cursor <= 15 && !scrolledToOddStart; cursor++) {
            tui.update(new KeyPressMessage(new Key(KeyType.KeyDown)));
            String view = tui.view();
            String stripped = stripAnsi(view);
            boolean firstRowVisible = view.lines().map(LocarisTuiSmokeTest::stripAnsi)
                    .anyMatch(line -> line.contains("AVAILABLE") && line.contains("FULL"));
            List<String> visibleNow = extraShelfCodes.stream()
                    .filter(code -> stripped.contains(code)).toList();
            int start = firstRowVisible || visibleNow.isEmpty() ? 0
                    : Integer.parseInt(visibleNow.get(0).substring(2));
            scrolledToOddStart = start > 0 && start % 2 == 1;
        }
        assertTrue(scrolledToOddStart,
                "Shelf viewport should scroll to an odd start row: " + stripAnsi(tui.view()));
        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        String scrolledView = tui.view();
        String scrolledStripped = stripAnsi(scrolledView);
        List<String> visibleCodes = extraShelfCodes.stream()
                .filter(code -> scrolledStripped.contains(code)).toList();
        if (!critCode.isEmpty()) {
            assertTrue(visibleCodes.size() >= 2,
                    "Scrolled viewport should show several shelf rows: " + visibleCodes);
            for (String code : visibleCodes) {
                boolean full = Integer.parseInt(code.substring(2)) % 2 == 0;
                String line = scrolledView.lines()
                        .filter(candidate -> stripAnsi(candidate).contains(code))
                        .findFirst().orElse("");
                assertTrue(!line.isEmpty(), "Visible shelf row should render for " + code);
                if (full) {
                    assertTrue(line.contains(critCode + "FULL"),
                            code + " trailing FULL should be colored critical: " + line);
                } else {
                    assertTrue(line.contains(okCode + "AVAILABLE"),
                            code + " trailing AVAILABLE should be colored ok: " + line);
                }
            }
            String lastCode = visibleCodes.get(visibleCodes.size() - 1);
            boolean lastFull = Integer.parseInt(lastCode.substring(2)) % 2 == 0;
            String lastLine = scrolledView.lines()
                    .filter(candidate -> stripAnsi(candidate).contains(lastCode))
                    .findFirst().orElse("");
            assertTrue(lastFull ? lastLine.contains(critCode + "FULL")
                            : lastLine.contains(okCode + "AVAILABLE"),
                    "Last visible shelf row " + lastCode + " should be colored by its own status: "
                            + lastLine);
        }
        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'1'})));
        tui.update(new KeyPressMessage(new Key(KeyType.keyESC)));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'b'})));
        assertTrue(java.nio.file.Files.exists(dataDir.resolve("labels").resolve("F-1.png")),
                "Pressing b should export a Code 128 label PNG.");
        assertTrue(tui.view().contains("saved to"), tui.view());

        // Plain q (not Alt+Q, which now logs out) opens the request queue.
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'})));
        String queueView = tui.view();
        assertTrue(queueView.contains("REQUEST QUEUE"), queueView);
        assertTrue(queueView.contains("Active requests"), queueView);

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'n'})));
        assertTrue(tui.view().contains("New folder request"), tui.view());

        // An ambiguous reserve answer is rejected before any request is created.
        int requestsBefore = requests.queue().size();
        for (int i = 0; i < "F-1".length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyBS))); // clear prefilled selected folder
        }
        type(tui, "F-2");
        for (int i = 0; i < 5; i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // -> reserve-when-returned field
        }
        tui.update(new KeyPressMessage(new Key(KeyType.keyBS)));
        type(tui, "yellow");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR))); // submit
        assertTrue(tui.view().contains("Reserve when returned must be yes or no."), stripAnsi(tui.view()));
        assertEquals(requestsBefore, requests.queue().size(),
                "An ambiguous reserve answer must not create a request.");
    }

    @Test
    void archiveCandidatesScreenApprovesSelectedFolder() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        FolderRecord folder = archive.create(patient.id(), "F-OLD", "A-01", admin.username());
        replaceFolder(storage, folder.withState(false, "", folder.status(), folder.borrower(), folder.department(),
                folder.runner(), folder.dueDate(), LocalDate.now().minusMonths(7)));
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'a'}, true)));
        String candidatesView = tui.view();
        assertTrue(candidatesView.contains("ARCHIVE CANDIDATES"), candidatesView);
        assertTrue(candidatesView.contains("F-OLD"), candidatesView);
        assertTrue(candidatesView.contains("approve"), candidatesView);

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'a'})));
        assertTrue(archive.findByNumber("F-OLD").orElseThrow().archived(),
                "Approving from the candidates screen must archive the folder.");
        var archiveLogEntry = storage.readList(Storage.LOGS, com.locaris.models.LogEntry.class).stream()
                .filter(t -> "ARCHIVE".equals(t.action()) && "F-OLD".equals(t.folderNumber()))
                .findFirst().orElseThrow();
        assertTrue(archiveLogEntry.fromLocation().contains("A-01"),
                "Logs FROM should be the shelf, was: " + archiveLogEntry.fromLocation());
        assertTrue(tui.view().contains("approved and moved"), tui.view());
    }

    @Test
    void archiveCandidatesSpaceSelectsThenApprovesSelectedAndAll() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        var patient = patients.findByNumber("P-1").orElseThrow();
        FolderRecord first = archive.create(patient.id(), "F-OLD-1", "A-01", admin.username());
        FolderRecord second = archive.create(patient.id(), "F-OLD-2", "A-01", admin.username());
        replaceFolder(storage, first.withState(false, "", first.status(), first.borrower(), first.department(),
                first.runner(), first.dueDate(), LocalDate.now().minusMonths(8)));
        replaceFolder(storage, second.withState(false, "", second.status(), second.borrower(), second.department(),
                second.runner(), second.dueDate(), LocalDate.now().minusMonths(7)));
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);

        tui.update(new WindowSizeMessage(120, 34));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'a'}, true)));
        assertTrue(tui.view().contains("F-OLD-1") && tui.view().contains("Candidates: 2"), tui.view());

        // Candidates are oldest-first, so the cursor starts on F-OLD-1 (8 months).
        // A real space-bar press arrives as KeySpace; select it, then approve selected.
        tui.update(new KeyPressMessage(new Key(KeyType.KeySpace)));
        assertTrue(tui.view().contains("[x]"), tui.view());
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'a'})));
        assertTrue(archive.findByNumber("F-OLD-1").orElseThrow().archived(),
                "Space-selected candidate must be archived by 'a'.");
        assertTrue(!archive.findByNumber("F-OLD-2").orElseThrow().archived(),
                "Unselected candidate must remain unarchived.");

        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'p'})));
        assertTrue(archive.findByNumber("F-OLD-2").orElseThrow().archived(),
                "'p' must approve all remaining candidates.");
    }

    @Test
    void rendersAtSmallAndLargeReferenceLayouts() throws Exception {
        Storage storage = new Storage(dataDir);
        storage.initialize();
        AuthenticationService auth = new AuthenticationService(storage);
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        DashboardService dashboard = new DashboardService(storage, shelves);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                java.time.Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                java.time.Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        EmployeeService employees = new EmployeeService(storage);
        employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        shelves.create("A-01", 50, 60, "admin");
        patients.create("P-1", "Demo Patient", null, "", "", "admin");
        var patient = patients.findByNumber("P-1").orElseThrow();
        archive.create(patient.id(), "F-1", "A-01", "admin");
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies,
                notifications, missing, requests, barcodes);

        for (int[] size : new int[][]{{80, 24}, {120, 34}}) {
            tui.update(new WindowSizeMessage(size[0], size[1]));
            String rendered = tui.view();
            assertTrue(rendered.contains("LOCARIS"), "Layout " + size[0] + "x" + size[1] + " should render.");
            var oversized = rendered.lines().map(LocarisTuiSmokeTest::stripAnsi)
                    .filter(line -> line.length() > size[0]).toList();
            assertTrue(oversized.isEmpty(), () -> "Oversized lines at " + size[0] + "x" + size[1] + ": " + oversized);
        }

        // After login, every main screen (plus the policy/patient forms)
        // must fit the terminal height at both small and reference sizes:
        // no footer or notice lines clipped below the last row.
        tui.update(new WindowSizeMessage(80, 24));
        type(tui, "admin");
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, "admin123");
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
        tourScreensFittingHeight(tui, 80, 24, false);

        tui.update(new WindowSizeMessage(120, 34));
        tourScreensFittingHeight(tui, 120, 34, true);
    }

    /** Visits every main screen/form and asserts the view fits the terminal height and width. */
    private void tourScreensFittingHeight(LocarisTui tui, int width, int height, boolean resetFirst) {
        if (resetFirst) {
            pressKey(tui, KeyType.keyESC); // request form -> queue overlay table
            pressKey(tui, KeyType.keyESC); // overlay -> underlying screen, menu zone
            pressRune(tui, '1'); // Find screen (enters its search box)
            pressKey(tui, KeyType.keyESC); // back to the menu zone so digits navigate again
        }
        assertScreenFits(tui, "Find", "FIND FOLDER", width, height);
        pressRune(tui, '2');
        assertScreenFits(tui, "Check out form", "CHECK OUT", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '3');
        assertScreenFits(tui, "Return form", "RETURN", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '4');
        assertScreenFits(tui, "Transfer form", "WARD TRANSFER", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '5');
        assertScreenFits(tui, "Request queue screen", "REQUEST QUEUE", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '6');
        assertScreenFits(tui, "Shelf capacity", "SHELF CAPACITY", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '7');
        assertScreenFits(tui, "Archive", "restore to original shelf", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '8');
        assertScreenFits(tui, "Logs", "LOGS", width, height);
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '9');
        assertScreenFits(tui, "Patients", "PATIENT NO", width, height);
        if (width == 80) {
            String menuLine = compactMenuLine(tui);
            assertTrue(menuLine.contains("9 Patients"),
                    "Compact menu at 80 cols should show the selected Patients token: " + menuLine);
        }
        pressKey(tui, KeyType.keyESC);
        pressKey(tui, KeyType.KeyUp);
        pressRune(tui, '0');
        assertScreenFits(tui, "Employees", "USERNAME", width, height);
        if (width == 80) {
            String menuLine = compactMenuLine(tui);
            assertTrue(menuLine.contains("0 Employees"),
                    "Compact menu at 80 cols should show the selected Employees token: " + menuLine);
        }
        pressKey(tui, KeyType.keyESC);
        pressAltRune(tui, 'm');
        assertScreenFits(tui, "Missing overlay", "Awaiting confirmation", width, height);
        pressKey(tui, KeyType.keyESC);
        pressAltRune(tui, 'i');
        assertScreenFits(tui, "Inbox overlay", "NOTIFICATION INBOX", width, height);
        pressKey(tui, KeyType.keyESC);
        pressAltRune(tui, 'a');
        assertScreenFits(tui, "Archive candidates", "ARCHIVE CANDIDATES", width, height);
        pressKey(tui, KeyType.keyESC);
        pressAltRune(tui, 'p');
        assertScreenFits(tui, "Policy form", "OPERATIONAL POLICIES", width, height);
        pressKey(tui, KeyType.keyESC);
        pressAltRune(tui, 'n');
        assertScreenFits(tui, "Patient form", "ADD PATIENT AND FOLDER", width, height);
        pressKey(tui, KeyType.keyESC);
        pressRune(tui, 'q');
        assertScreenFits(tui, "Request queue overlay", "REQUEST QUEUE", width, height);
        pressRune(tui, 'n');
        assertScreenFits(tui, "Request form", "New folder request", width, height);
    }

    private static void assertScreenFits(LocarisTui tui, String label, String expected, int width, int height) {
        String view = tui.view();
        long lines = view.lines().count();
        assertTrue(lines <= height, label + " at " + width + "x" + height + " rendered " + lines
                + " lines (terminal height " + height + "):\n" + stripAnsi(view));
        var oversized = view.lines().map(LocarisTuiSmokeTest::stripAnsi)
                .filter(line -> line.length() > width).toList();
        assertTrue(oversized.isEmpty(), () -> label + " oversized lines at " + width + "x" + height + ": " + oversized);
        assertTrue(stripAnsi(view).contains(expected),
                label + " screen should show '" + expected + "':\n" + stripAnsi(view));
    }

    private static String compactMenuLine(LocarisTui tui) {
        return tui.view().lines().map(LocarisTuiSmokeTest::stripAnsi)
                .filter(line -> line.contains("MENU")).findFirst().orElse("");
    }

    private static void pressKey(LocarisTui tui, KeyType type) {
        tui.update(new KeyPressMessage(new Key(type)));
    }

    private static void pressRune(LocarisTui tui, char character) {
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{character})));
    }

    private static void pressAltRune(LocarisTui tui, char character) {
        tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{character}, true)));
    }

    private static void type(LocarisTui tui, String value) {
        for (char character : value.toCharArray()) {
            tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{character})));
        }
    }

    private static String stripAnsi(String value) {
        return value.replaceAll("\\u001B\\[[;?0-9]*[ -/]*[@-~]", "");
    }

    /** Fixture setup only: writes a folder state directly, bypassing the restricted descriptive update(). */
    private static void replaceFolder(Storage storage, FolderRecord updated) throws Exception {
        var folders = new java.util.ArrayList<>(storage.readList(Storage.FOLDERS, FolderRecord.class));
        for (int i = 0; i < folders.size(); i++) {
            if (folders.get(i).id().equals(updated.id())) {
                folders.set(i, updated);
                break;
            }
        }
        storage.writeList(Storage.FOLDERS, folders);
    }
}

