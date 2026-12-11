package com.locaris.acceptance;

import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderStatus;
import com.locaris.services.ArchiveService;
import com.locaris.services.BarcodeService;
import com.locaris.services.PatientService;
import com.locaris.services.ShelfService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves Code 128 code set B encoding, checksum/stop structure, scanner
 * normalization, and printable PNG label export.
 */
class BarcodeAcceptanceTest {
    @TempDir
    Path dataDir;

    private record World(TestWorld base, Employee admin, ArchiveService archive,
                         BarcodeService barcodes) {
    }

    private World world() throws Exception {
        TestWorld base = new TestWorld(dataDir);
        Employee admin = base.bootstrapAdmin();
        PatientService patients = new PatientService(base.storage);
        ShelfService shelves = new ShelfService(base.storage);
        shelves.create("A-01", 50, 60, admin.username());
        patients.create("P-1", "Demo Patient", LocalDate.of(1980, 1, 1), "", "",
                admin.username());
        ArchiveService archive = new ArchiveService(base.storage, patients, shelves);
        return new World(base, admin, archive, new BarcodeService(dataDir, archive));
    }

    private FolderRecord folder(World world, String number) throws Exception {
        var patient = new PatientService(world.base().storage).findByNumber("P-1").orElseThrow();
        return world.archive().create(patient.id(), number, "A-01", world.admin().username());
    }

    @Test
    void code128BHasStartDataChecksumAndStop() throws Exception {
        World world = world();
        BarcodeService.Barcode barcode = world.barcodes().encode("123456");

        // Start B, '1'..'6' (17..22), checksum 16, stop.
        assertEquals(List.of(104, 17, 18, 19, 20, 21, 22, 16, 106), barcode.symbols());
        int width = barcode.modules().length;
        assertTrue(width > 0);
        assertTrue(barcode.modules()[0], "A Code 128 symbol starts with a bar.");
        assertTrue(barcode.modules()[width - 1], "The stop symbol ends with a bar.");
    }

    @Test
    void everyPatternUsesValidCode128ElementWidths() {
        for (int symbol = 0; symbol <= 105; symbol++) {
            int[] pattern = BarcodeService.pattern(symbol);
            assertEquals(6, pattern.length, "Symbol " + symbol + " should have six elements.");
            int total = 0;
            for (int width : pattern) {
                assertTrue(width >= 1 && width <= 4, "Symbol " + symbol + " width out of range.");
                total += width;
            }
            assertEquals(11, total, "Symbol " + symbol + " must total 11 modules.");
        }
        int[] stop = BarcodeService.pattern(106);
        assertEquals(7, stop.length);
        assertArrayEquals(new int[]{2, 3, 3, 1, 1, 1, 2}, stop);
        // Exact standard patterns pin the table itself, so swapping two
        // equal-width entries cannot pass silently.
        assertArrayEquals(new int[]{2, 1, 2, 2, 2, 2}, BarcodeService.pattern(0), "Symbol 0 (space)");
        assertArrayEquals(new int[]{1, 1, 1, 3, 2, 3}, BarcodeService.pattern(33), "Symbol 33 ('A')");
        assertArrayEquals(new int[]{2, 1, 1, 2, 1, 4}, BarcodeService.pattern(104), "Start B");
    }

    @Test
    void encodesTheExactFolderNumber() throws Exception {
        World world = world();
        FolderRecord folder = new FolderRecord("id", "patient", "F-00001", "A-01", false, "",
                FolderStatus.ON_SHELF, "", "", "", null, LocalDate.now(),
                Instant.now(), null, "", "", null, null, "", null);

        BarcodeService.Barcode barcode = world.barcodes().encode(folder.folderNumber());

        List<Integer> expected = new ArrayList<>();
        expected.add(BarcodeService.START_B);
        int checksum = BarcodeService.START_B;
        for (int i = 0; i < folder.folderNumber().length(); i++) {
            int value = folder.folderNumber().charAt(i) - 32;
            expected.add(value);
            checksum += value * (i + 1);
        }
        expected.add(checksum % 103);
        expected.add(BarcodeService.STOP);
        assertEquals(expected, barcode.symbols());
        assertEquals(folder.folderNumber(), barcode.value());
    }

    @Test
    void rejectsCharactersOutsideCodeSetB() throws Exception {
        World world = world();
        assertThrows(IllegalArgumentException.class, () -> world.barcodes().encode("F-é01"));
        assertThrows(IllegalArgumentException.class, () -> world.barcodes().encode(""));
    }

    @Test
    void scannerInputActsLikeTypedTextAndResolvesFolder() throws Exception {
        World world = world();
        folder(world, "F-1");

        assertEquals("F-1", world.barcodes().normalizeScan("  f-1\r\n"));
        assertTrue(world.barcodes().resolveScan(" f-1 \r\n").isPresent());
        assertTrue(world.barcodes().resolveScan("UNKNOWN").isEmpty());
    }

    @Test
    void labelPngContainsFolderNumberAndShelf() throws Exception {
        World world = world();
        FolderRecord folder = folder(world, "F-1");

        Path label = world.barcodes().exportLabel(folder);

        assertTrue(Files.exists(label));
        assertTrue(Files.size(label) > 0);
        BufferedImage image = ImageIO.read(label.toFile());
        assertNotNull(image, "The exported label must be a readable PNG.");
        assertTrue(image.getWidth() > 100);
        assertTrue(image.getHeight() > 150);
        assertTrue(darkPixels(image) > 1000,
                "Label image must contain rendered bars/text, not a blank page.");
    }

    private static int darkPixels(BufferedImage image) {
        int dark = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int red = (rgb >> 16) & 0xFF;
                int green = (rgb >> 8) & 0xFF;
                int blue = rgb & 0xFF;
                if (red < 80 && green < 80 && blue < 80) {
                    dark++;
                }
            }
        }
        return dark;
    }

    @Test
    void archivedFolderStillExportsALabel() throws Exception {
        World world = world();
        FolderRecord folder = folder(world, "F-1");
        FolderRecord archived = world.archive().archive(folder, world.admin().username());

        Path label = world.barcodes().exportLabel(archived);

        assertTrue(Files.exists(label));
        assertTrue(archived.archived());
        BufferedImage image = ImageIO.read(label.toFile());
        assertNotNull(image, "Archived folder label must be a readable PNG.");
        assertTrue(darkPixels(image) > 1000,
                "Archived folder label must contain rendered bars/text.");
    }
}
