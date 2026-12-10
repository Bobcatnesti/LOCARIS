package com.locaris.core;

import com.locaris.Config;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.EmployeeService;
import com.locaris.services.MissingService;
import com.locaris.services.NotificationService;
import com.locaris.services.PatientService;
import com.locaris.services.PolicyService;
import com.locaris.services.ShelfService;

import java.time.Clock;
import java.time.LocalDate;
import java.nio.file.Path;
import java.util.List;

/**
 * Creates a deterministic, clearly fictional demo dataset.
 *
 * <p>Target: 20 employee accounts, 4 shelves, and 153 folders. The three
 * primary demo logins are {@code admin/admin123}, {@code doctor/doctor123}, and
 * {@code reception/reception123}. The seeder is idempotent: rerunning it fills
 * only the missing records and never overwrites user data.</p>
 */
public final class DemoDataSeeder {
    private static final int TARGET_ACCOUNTS = 20;
    private static final int TARGET_FOLDERS = 153;
    private static final List<String> SHELF_CODES = List.of("DEMO-A", "DEMO-B", "DEMO-C", "DEMO-D");
    private static final List<String> WARDS = List.of("Ward A", "Ward B", "Ward C", "Ward D");
    private static final String RECOVERY = "recover123";

    private DemoDataSeeder() {
    }

    public static void main(String[] args) throws Exception {
        seed(new Config().dataDirectory());
    }

    /** Seeds the deterministic demo dataset into any data directory. */
    public static void seed(Path dataDirectory) throws Exception {
        Storage storage = new Storage(dataDirectory);
        storage.initialize();

        EmployeeService employees = new EmployeeService(storage);
        Employee admin = employees.ensureBootstrapAdmin("admin", "Records Administrator", "admin123", "LOCARIS1");
        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);
        PolicyService policies = new PolicyService(storage);
        NotificationService notifications = new NotificationService(storage);
        MissingService missing = new MissingService(storage, archive, notifications, policies,
                Clock.systemDefaultZone());

        ensureAccount(employees, admin, "doctor", "Dr. Demo", Roles.DOCTOR,
                "DEMO-H-0002", "Ward A", "Mon-Fri 08:00-17:00", "doctor123");
        ensureAccount(employees, admin, "reception", "Demo Reception", Roles.RECEPTIONIST,
                "DEMO-H-0003", "Reception", "", "reception123");
        ensureAccount(employees, admin, "records", "Demo Records Officer", Roles.RECORDS_OFFICER,
                "DEMO-H-0004", "Records", "", "records123");
        fillAccounts(employees, admin);

        for (String code : SHELF_CODES) {
            if (shelves.findByCode(code).isEmpty()) shelves.create(code, 50, 60, admin.username());
        }

        List<Employee> doctors = employees.list().stream().filter(employee -> Roles.isDoctor(employee)
                && employee.active()).toList();
        List<Employee> nurses = employees.list().stream().filter(employee -> Roles.isNurse(employee)
                && employee.active()).toList();

        int added = seedFolders(patients, shelves, archive, circulation, admin, doctors, nurses);
        missing.applyLifecycle();
        seedClaims(missing, archive, admin, doctors);

        System.out.printf("Demo data ready: %d employees, %d shelves, %d patients, %d folders (%d added).%n",
                employees.list().size(), shelves.list().size(), patients.list().size(),
                archive.list().size(), added);
        System.out.println("Sign in with:");
        System.out.println("  admin     / admin123");
        System.out.println("  doctor    / doctor123");
        System.out.println("  reception / reception123");
        System.out.println("All demo accounts use recovery code: " + RECOVERY);
    }

    private static void fillAccounts(EmployeeService employees, Employee admin) throws Exception {
        List<DemoAccount> templates = accountTemplates();
        for (DemoAccount template : templates) {
            if (employees.list().size() >= TARGET_ACCOUNTS) return;
            ensureAccount(employees, admin, template.username(), template.displayName(), template.role(),
                    template.hospitalId(), template.department(), template.schedule(), template.password());
        }
    }

    private static void ensureAccount(EmployeeService employees, Employee admin, String username,
                                      String displayName, String role, String hospitalId, String department,
                                      String schedule, String password) throws Exception {
        if (employees.findByUsername(username).isPresent()) return;
        employees.create(admin, username, displayName, role, hospitalId, department, schedule,
                password, RECOVERY);
    }

    private static int seedFolders(PatientService patients, ShelfService shelves, ArchiveService archive,
                                   CirculationService circulation, Employee admin, List<Employee> doctors,
                                   List<Employee> nurses) throws Exception {
        int added = 0;
        LocalDate today = LocalDate.now();
        java.util.Set<String> existingFolders = new java.util.HashSet<>();
        for (FolderRecord existing : archive.list()) {
            existingFolders.add(existing.folderNumber());
        }
        for (int index = 1; existingFolders.size() < TARGET_FOLDERS && index <= TARGET_FOLDERS * 2; index++) {
            String patientNumber = String.format("DEMO-P-%04d", index);
            String folderNumber = String.format("DEMO-F-%04d", 1000 + index);
            if (existingFolders.contains(folderNumber)) continue;

            Patient patient = patients.findByNumber(patientNumber).orElse(null);
            if (patient == null) {
                patient = patients.create(patientNumber, "Demo Patient " + String.format("%03d", index),
                        LocalDate.of(1950 + (index % 50), 1 + (index % 12), 1 + (index % 27)),
                        "", "FICTIONAL DEMO DATA — not a real patient.", admin.username());
            }

            String shelfCode = SHELF_CODES.get((index - 1) % SHELF_CODES.size());
            FolderRecord folder = archive.create(patient.id(), folderNumber, shelfCode, admin.username());
            existingFolders.add(folderNumber);
            added++;

            String ward = WARDS.get((index - 1) % WARDS.size());
            String borrower = doctors.isEmpty() ? "Dr. Demo" : doctors.get(index % doctors.size()).displayName();
            String runner = nurses.isEmpty() ? "" : nurses.get(index % nurses.size()).displayName();

            if (index % 13 == 0) {
                FolderRecord archived = archive.archive(folder, admin.username());
                circulation.archiveEvent(folder, archived, admin.username());
            } else if (index % 11 == 0) {
                circulation.checkout(folderNumber, borrower, ward, runner, today.minusDays(9), admin.username());
            } else if (index % 7 == 0) {
                circulation.checkout(folderNumber, borrower, ward, runner, today.minusDays(4), admin.username());
            } else if (index % 5 == 0) {
                circulation.checkout(folderNumber, borrower, ward, runner, today.minusDays(2), admin.username());
            }
        }
        return added;
    }

    private static void seedClaims(MissingService missing, ArchiveService archive, Employee admin,
                                  List<Employee> doctors) throws Exception {
        if (doctors.isEmpty()) return;
        Employee doctor = doctors.get(0);
        int missingClaims = 0;
        int borrowedClaims = 0;
        for (FolderRecord folder : archive.list()) {
            if (folder.status() == FolderStatus.MISSING && missingClaims < 4) {
                missing.claim(admin, folder.folderNumber(), doctor.id());
                missingClaims++;
            } else if (folder.status() == FolderStatus.BORROWED && borrowedClaims < 6
                    && folder.dueDate() != null
                    && folder.dueDate().isBefore(LocalDate.now().minusDays(2))) {
                missing.claim(admin, folder.folderNumber(), doctor.id());
                borrowedClaims++;
            }
        }
    }

    private static List<DemoAccount> accountTemplates() {
        return List.of(
                new DemoAccount("nurse1", "Demo Nurse One", Roles.NURSE, "DEMO-H-0005", "Ward A", "", "demo1234"),
                new DemoAccount("nurse2", "Demo Nurse Two", Roles.NURSE, "DEMO-H-0006", "Ward B", "", "demo1234"),
                new DemoAccount("clerk1", "Demo Clerk One", Roles.CLERK, "DEMO-H-0007", "Front desk", "", "demo1234"),
                new DemoAccount("doctor2", "Dr. Two", Roles.DOCTOR, "DEMO-H-0008", "Ward B",
                        "Mon-Fri 08:00-16:00", "demo1234"),
                new DemoAccount("reception2", "Demo Reception Two", Roles.RECEPTIONIST, "DEMO-H-0009",
                        "Reception", "", "demo1234"),
                new DemoAccount("nurse3", "Demo Nurse Three", Roles.NURSE, "DEMO-H-0010", "Ward C", "", "demo1234"),
                new DemoAccount("doctor3", "Dr. Three", Roles.DOCTOR, "DEMO-H-0011", "Ward C",
                        "Mon-Fri 09:00-17:00", "demo1234"),
                new DemoAccount("clerk2", "Demo Clerk Two", Roles.CLERK, "DEMO-H-0012", "Records", "", "demo1234"),
                new DemoAccount("nurse4", "Demo Nurse Four", Roles.NURSE, "DEMO-H-0013", "Ward D", "", "demo1234"),
                new DemoAccount("doctor4", "Dr. Four", Roles.DOCTOR, "DEMO-H-0014", "Ward D",
                        "Mon-Fri 08:00-17:00", "demo1234"),
                new DemoAccount("reception3", "Demo Reception Three", Roles.RECEPTIONIST, "DEMO-H-0015",
                        "Reception", "", "demo1234"),
                new DemoAccount("nurse5", "Demo Nurse Five", Roles.NURSE, "DEMO-H-0016", "Ward A", "", "demo1234"),
                new DemoAccount("clerk3", "Demo Clerk Three", Roles.CLERK, "DEMO-H-0017", "Front desk", "", "demo1234"),
                new DemoAccount("doctor5", "Dr. Five", Roles.DOCTOR, "DEMO-H-0018", "Ward B",
                        "Mon-Fri 10:00-18:00", "demo1234"),
                new DemoAccount("nurse6", "Demo Nurse Six", Roles.NURSE, "DEMO-H-0019", "Ward C", "", "demo1234"),
                new DemoAccount("clerk4", "Demo Clerk Four", Roles.CLERK, "DEMO-H-0020", "Records", "", "demo1234"));
    }

    private record DemoAccount(String username, String displayName, String role, String hospitalId,
                               String department, String schedule, String password) { }
}
