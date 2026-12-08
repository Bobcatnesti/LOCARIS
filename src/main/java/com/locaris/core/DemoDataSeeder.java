package com.locaris.core;

import com.locaris.Config;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.services.ArchiveService;
import com.locaris.services.CirculationService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;

import java.time.LocalDate;
import java.util.List;

/** Adds a small, clearly fictional dataset for trying the Single Mode TUI. */
public final class DemoDataSeeder {
    private static final String ACTOR = "DEMO-SEED";

    private DemoDataSeeder() {
    }

    public static void main(String[] args) throws Exception {
        Config config = new Config();
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();

        PatientService patients = new PatientService(storage);
        ShelfService shelves = new ShelfService(storage);
        ArchiveService archive = new ArchiveService(storage, patients, shelves);
        CirculationService circulation = new CirculationService(storage, archive);

        ensureShelf(shelves, "DEMO-A");
        ensureShelf(shelves, "DEMO-B");

        int patientCount = 0;
        int folderCount = 0;
        for (DemoRecord sample : samples()) {
            Patient patient = patients.findByNumber(sample.patientNumber()).orElse(null);
            if (patient == null) {
                patient = patients.create(sample.patientNumber(), sample.name(), sample.dateOfBirth(), "",
                        "FICTIONAL DEMO DATA — not a real patient.");
                patientCount++;
            }

            FolderRecord folder = archive.findByNumber(sample.folderNumber()).orElse(null);
            if (folder == null) {
                folder = archive.create(patient.id(), sample.folderNumber(), sample.shelfCode());
                folderCount++;
            }

            if (folder.status() != FolderStatus.ON_SHELF || folder.archived()) continue;
            switch (sample.state()) {
                case BORROWED -> circulation.checkout(folder.folderNumber(), "Demo Clinician", "DEMO Ward",
                        "Demo Runner", LocalDate.now().minusDays(2), ACTOR);
                case MISSING -> circulation.markMissing(folder.folderNumber(), ACTOR);
                case ARCHIVED -> {
                    FolderRecord archived = archive.archive(folder);
                    circulation.archiveEvent(folder, archived, ACTOR);
                }
                case ON_SHELF -> { }
            }
        }

        System.out.printf("Demo data ready: %d patients, %d folders added; 2 demo shelves available.%n",
                patientCount, folderCount);
    }

    private static void ensureShelf(ShelfService shelves, String code) throws Exception {
        if (shelves.findByCode(code).isEmpty()) shelves.create(code, 50, 60);
    }

    private static List<DemoRecord> samples() {
        return List.of(
                new DemoRecord("DEMO-P-1001", "Sample Patient Alpha", LocalDate.of(1988, 4, 12),
                        "DEMO-F-1001", "DEMO-A", State.ON_SHELF),
                new DemoRecord("DEMO-P-1002", "Sample Patient Bravo", LocalDate.of(1976, 9, 3),
                        "DEMO-F-1002", "DEMO-A", State.BORROWED),
                new DemoRecord("DEMO-P-1003", "Sample Patient Charlie", LocalDate.of(1994, 1, 25),
                        "DEMO-F-1003", "DEMO-B", State.MISSING),
                new DemoRecord("DEMO-P-1004", "Sample Patient Delta", LocalDate.of(2001, 7, 8),
                        "DEMO-F-1004", "DEMO-B", State.ARCHIVED)
        );
    }

    private enum State { ON_SHELF, BORROWED, MISSING, ARCHIVED }

    private record DemoRecord(String patientNumber, String name, LocalDate dateOfBirth,
                              String folderNumber, String shelfCode, State state) { }
}
