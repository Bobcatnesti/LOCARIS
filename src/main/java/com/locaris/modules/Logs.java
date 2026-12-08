package com.locaris.modules;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class Logs {
    private static BufferedWriter writer;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    public static void initialize(Path logPath) throws IOException {
        Files.createDirectories(logPath.getParent());

        writer = Files.newBufferedWriter(
            logPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND
        );

        Logs.log("LOCARIS Logs initialized.");
    }

    public static synchronized void log(String message) {
        String entry = "[" + FORMATTER.format(LocalDateTime.now()) + "] " + message;

        try {
            if (writer == null) {
                return;
            }
            writer.write(entry);
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            // Logging must not write to the terminal stream while the TUI is active.
        }
    }

    public static void error(String message, Throwable error) {
        log("ERROR: " + message + (error == null ? "" : " - " + error.getMessage()));
    }

    public static void close() throws IOException {
        if (writer != null) {
            writer.flush();
            writer.close();
            writer = null;
        }
    }
}
