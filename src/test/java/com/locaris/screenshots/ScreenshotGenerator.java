package com.locaris.screenshots;

import com.locaris.Config;
import com.locaris.core.DemoDataSeeder;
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
import com.locaris.tui.LocarisTui;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.WindowSizeMessage;
import com.williamcallahan.tui4j.compat.bubbletea.input.key.Key;
import com.williamcallahan.tui4j.compat.bubbletea.input.key.KeyType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

/**
 * Regenerates the text screenshots under {@code docs/screenshots/}
 * (Problem 4): login shell, admin Find folder, Records Officer archive
 * candidates, and one capture per role workspace at 120x34.
 *
 * <p>Usage (after {@code mvn -o package -DskipTests}):</p>
 * <pre>
 * java -cp "target\test-classes;target\locaris-1.0-SNAPSHOT.jar" ^
 *   com.locaris.screenshots.ScreenshotGenerator &lt;dataDir&gt; &lt;outputDir&gt;
 * </pre>
 * The data dir is seeded with the demo dataset (use a throwaway dir;
 * the generator never writes to the repo's own data).
 */
public final class ScreenshotGenerator {
    private ScreenshotGenerator() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException(
                    "Usage: ScreenshotGenerator <dataDir> <outputDir>");
        }
        Path dataDir = Path.of(args[0]);
        Path outDir = Path.of(args[1]);
        Files.createDirectories(outDir);
        DemoDataSeeder.seed(dataDir);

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
                Clock.systemDefaultZone());
        RequestService requests = new RequestService(storage, archive, policies, notifications,
                Clock.systemDefaultZone());
        circulation.setRequestHook(requests);
        BarcodeService barcodes = new BarcodeService(dataDir, archive);
        LocarisTui tui = new LocarisTui(new Config(), storage, auth, patients, shelves, archive,
                circulation, dashboard, employees, policies, notifications, missing, requests, barcodes);
        tui.update(new WindowSizeMessage(120, 34));

        write(outDir, "01-login-120x34.txt", tui);

        String[][] roles = {
                {"admin", "admin123"},
                {"doctor", "doctor123"},
                {"records", "records123"},
                {"clerk", "clerk123"},
                {"reception", "reception123"},
                {"nurse", "nurse123"},
        };
        for (String[] role : roles) {
            login(tui, role[0], role[1]);
            write(outDir, "10-role-" + role[0] + "-120x34.txt", tui);
            if (role[0].equals("admin")) {
                write(outDir, "02-find-folder-120x34.txt", tui);
            }
            if (role[0].equals("records")) {
                tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'a'}, true)));
                write(outDir, "03-archive-candidates-120x34.txt", tui);
            }
            tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{'q'}, true)));
        }
    }

    private static void write(Path outDir, String name, LocarisTui tui) throws Exception {
        String stripped = tui.view().replaceAll("\\u001B\\[[;?0-9]*[ -/]*[@-~]", "");
        Path out = outDir.resolve(name);
        Files.writeString(out, stripped.endsWith("\n") ? stripped : stripped + "\n");
        System.out.println("wrote " + out);
    }

    private static void login(LocarisTui tui, String username, String password) {
        type(tui, username);
        tui.update(new KeyPressMessage(new Key(KeyType.keyHT)));
        type(tui, password);
        tui.update(new KeyPressMessage(new Key(KeyType.keyCR)));
    }

    private static void type(LocarisTui tui, String text) {
        for (int i = 0; i < text.length(); i++) {
            tui.update(new KeyPressMessage(new Key(KeyType.KeyRunes, new char[]{text.charAt(i)})));
        }
    }
}
