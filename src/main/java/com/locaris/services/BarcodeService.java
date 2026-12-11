package com.locaris.services;

import com.locaris.models.FolderRecord;
import com.locaris.utils.Validation;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure-Java Code 128 (code set B) generation and printable label export.
 *
 * <p>Folder numbers are short ASCII strings such as {@code F-00001}, so code
 * set B covers every supported value. The encoder builds start/data/checksum/
 * stop symbol values, expands them into bar/space modules, and renders a PNG
 * label with the folder number and shelf. Scanners that type the value are
 * normalized by {@link #normalizeScan(String)}.</p>
 */
public final class BarcodeService {
    public static final int START_B = 104;
    public static final int STOP = 106;
    private static final int QUIET_ZONE_MODULES = 10;
    private static final int MODULE_PIXELS = 3;
    private static final int BAR_HEIGHT = 120;

    /**
     * Code 128 element widths, six digits per symbol (bar, space, bar, space,
     * bar, space). The stop symbol has seven elements.
     */
    private static final int[][] PATTERNS = {
            {2, 1, 2, 2, 2, 2}, {2, 2, 2, 1, 2, 2}, {2, 2, 2, 2, 2, 1}, {1, 2, 1, 2, 2, 3},
            {1, 2, 1, 3, 2, 2}, {1, 3, 1, 2, 2, 2}, {1, 2, 2, 2, 1, 3}, {1, 2, 2, 3, 1, 2},
            {1, 3, 2, 2, 1, 2}, {2, 2, 1, 2, 1, 3}, {2, 2, 1, 3, 1, 2}, {2, 3, 1, 2, 1, 2},
            {1, 1, 2, 2, 3, 2}, {1, 2, 2, 1, 3, 2}, {1, 2, 2, 2, 3, 1}, {1, 1, 3, 2, 2, 2},
            {1, 2, 3, 1, 2, 2}, {1, 2, 3, 2, 2, 1}, {2, 2, 3, 2, 1, 1}, {2, 2, 1, 1, 3, 2},
            {2, 2, 1, 2, 3, 1}, {2, 1, 3, 2, 1, 2}, {2, 2, 3, 1, 1, 2}, {3, 1, 2, 1, 3, 1},
            {3, 1, 1, 2, 2, 2}, {3, 2, 1, 1, 2, 2}, {3, 2, 1, 2, 2, 1}, {3, 1, 2, 2, 1, 2},
            {3, 2, 2, 1, 1, 2}, {3, 2, 2, 2, 1, 1}, {2, 1, 2, 1, 2, 3}, {2, 1, 2, 3, 2, 1},
            {2, 3, 2, 1, 2, 1}, {1, 1, 1, 3, 2, 3}, {1, 3, 1, 1, 2, 3}, {1, 3, 1, 3, 2, 1},
            {1, 1, 2, 3, 1, 3}, {1, 3, 2, 1, 1, 3}, {1, 3, 2, 3, 1, 1}, {2, 1, 1, 3, 1, 3},
            {2, 3, 1, 1, 1, 3}, {2, 3, 1, 3, 1, 1}, {1, 1, 2, 1, 3, 3}, {1, 1, 2, 3, 3, 1},
            {1, 3, 2, 1, 3, 1}, {1, 1, 3, 1, 2, 3}, {1, 1, 3, 3, 2, 1}, {1, 3, 3, 1, 2, 1},
            {3, 1, 3, 1, 2, 1}, {2, 1, 1, 3, 3, 1}, {2, 3, 1, 1, 3, 1}, {2, 1, 3, 1, 1, 3},
            {2, 1, 3, 3, 1, 1}, {2, 1, 3, 1, 3, 1}, {3, 1, 1, 1, 2, 3}, {3, 1, 1, 3, 2, 1},
            {3, 3, 1, 1, 2, 1}, {3, 1, 2, 1, 1, 3}, {3, 1, 2, 3, 1, 1}, {3, 3, 2, 1, 1, 1},
            {3, 1, 4, 1, 1, 1}, {2, 2, 1, 4, 1, 1}, {4, 3, 1, 1, 1, 1}, {1, 1, 1, 2, 2, 4},
            {1, 1, 1, 4, 2, 2}, {1, 2, 1, 1, 2, 4}, {1, 2, 1, 4, 2, 1}, {1, 4, 1, 1, 2, 2},
            {1, 4, 1, 2, 2, 1}, {1, 1, 2, 2, 1, 4}, {1, 1, 2, 4, 1, 2}, {1, 2, 2, 1, 1, 4},
            {1, 2, 2, 4, 1, 1}, {1, 4, 2, 1, 1, 2}, {1, 4, 2, 2, 1, 1}, {2, 4, 1, 2, 1, 1},
            {2, 2, 1, 1, 1, 4}, {4, 1, 3, 1, 1, 1}, {2, 4, 1, 1, 1, 2}, {1, 3, 4, 1, 1, 1},
            {1, 1, 1, 2, 4, 2}, {1, 2, 1, 1, 4, 2}, {1, 2, 1, 2, 4, 1}, {1, 1, 4, 2, 1, 2},
            {1, 2, 4, 1, 1, 2}, {1, 2, 4, 2, 1, 1}, {4, 1, 1, 2, 1, 2}, {4, 2, 1, 1, 1, 2},
            {4, 2, 1, 2, 1, 1}, {2, 1, 2, 1, 4, 1}, {2, 1, 4, 1, 2, 1}, {4, 1, 2, 1, 2, 1},
            {1, 1, 1, 1, 4, 3}, {1, 1, 1, 3, 4, 1}, {1, 3, 1, 1, 4, 1}, {1, 1, 4, 1, 1, 3},
            {1, 1, 4, 3, 1, 1}, {4, 1, 1, 1, 1, 3}, {4, 1, 1, 3, 1, 1}, {1, 1, 3, 1, 4, 1},
            {1, 1, 4, 1, 3, 1}, {3, 1, 1, 1, 4, 1}, {4, 1, 1, 1, 3, 1}, {2, 1, 1, 4, 1, 2},
            {2, 1, 1, 2, 1, 4}, {2, 1, 1, 2, 3, 2}, {2, 3, 3, 1, 1, 1, 2}
    };

    private final Path dataDirectory;
    private final ArchiveService archive;

    public BarcodeService(Path dataDirectory, ArchiveService archive) {
        this.dataDirectory = dataDirectory.toAbsolutePath().normalize();
        this.archive = archive;
    }

    public record Barcode(String value, List<Integer> symbols, boolean[] modules) {
        public Barcode {
            modules = modules == null ? new boolean[0] : modules.clone();
        }

        /** Defensive copy so callers cannot mutate this barcode's modules. */
        @Override
        public boolean[] modules() {
            return modules.clone();
        }
    }

    /** Encodes a value with Code 128 code set B, including checksum and stop. */
    public Barcode encode(String input) {
        String value = Validation.required(input, "Barcode value");
        List<Integer> symbols = new ArrayList<>();
        symbols.add(START_B);
        int checksum = START_B;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < 32 || character > 126) {
                throw new IllegalArgumentException(
                        "Code 128 code set B only supports printable ASCII: '" + character + "'.");
            }
            int symbol = character - 32;
            symbols.add(symbol);
            checksum += symbol * (i + 1);
        }
        symbols.add(checksum % 103);
        symbols.add(STOP);

        List<Boolean> bits = new ArrayList<>();
        for (int symbol : symbols) {
            int[] widths = PATTERNS[symbol];
            boolean bar = true;
            for (int width : widths) {
                for (int unit = 0; unit < width; unit++) {
                    bits.add(bar);
                }
                bar = !bar;
            }
        }
        boolean[] modules = new boolean[bits.size()];
        for (int i = 0; i < modules.length; i++) modules[i] = bits.get(i);
        return new Barcode(value, List.copyOf(symbols), modules);
    }

    /**
     * Normalizes a scanner value. Scanners act like keyboards and may add
     * whitespace, a carriage return, or a line feed; folder numbers are
     * uppercase so the value is upper-cased as well.
     */
    public String normalizeScan(String raw) {
        String value = raw == null ? "" : raw.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
        return value;
    }

    /** Resolves a scanned value to an existing folder, if the number is known. */
    public Optional<FolderRecord> resolveScan(String raw) throws IOException {
        String number = normalizeScan(raw);
        if (number.isEmpty()) return Optional.empty();
        return archive.findByNumber(number);
    }

    /** Renders the label image in memory; no filesystem access is required. */
    public BufferedImage renderLabel(FolderRecord folder) {
        Barcode barcode = encode(folder.folderNumber());
        boolean[] modules = barcode.modules();
        int width = (modules.length + QUIET_ZONE_MODULES * 2) * MODULE_PIXELS;
        int textHeight = 90;
        BufferedImage image = new BufferedImage(width, BAR_HEIGHT + textHeight,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(Color.BLACK);
            for (int i = 0; i < modules.length; i++) {
                if (!modules[i]) continue;
                graphics.fillRect((QUIET_ZONE_MODULES + i) * MODULE_PIXELS, 10,
                        MODULE_PIXELS, BAR_HEIGHT);
            }
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 30));
            graphics.drawString(folder.folderNumber(), 24, BAR_HEIGHT + 38);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 19));
            String location = "Shelf: " + folder.shelfCode()
                    + (folder.slotLabel().isBlank() ? "" : "  Slot: " + folder.slotLabel());
            graphics.drawString(location, 24, BAR_HEIGHT + 68);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    /** Writes a printable PNG label under {@code <data>/labels/} via a temp file and atomic move. */
    public Path exportLabel(FolderRecord folder) throws IOException {
        Path directory = dataDirectory.resolve("labels");
        Files.createDirectories(directory);
        String safeName = folder.folderNumber().replaceAll("[^A-Za-z0-9._-]", "_");
        Path file = directory.resolve(safeName + ".png");
        BufferedImage image = renderLabel(folder);
        Path temporary = Files.createTempFile(directory, safeName, ".tmp.png");
        try {
            if (!ImageIO.write(image, "png", temporary.toFile())) {
                throw new IOException("No PNG writer is available.");
            }
            try {
                Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Cleanup must never mask the real export failure.
            }
        }
        return file;
    }

    /** Visible for tests: the raw element widths for a symbol. */
    public static int[] pattern(int symbol) {
        if (symbol < 0 || symbol >= PATTERNS.length) {
            throw new IllegalArgumentException("Code 128 symbol out of range: " + symbol);
        }
        return PATTERNS[symbol].clone();
    }
}
