package com.locaris.modules;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class Logs {
    private static BufferedWriter writer;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    public static synchronized void initialize(Path logPath) throws IOException {
        Path parent = logPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (writer != null) {
            // Re-initialization (e.g. Main switches from the early log path
            // to the configured one) must not leak the previous handle.
            try {
                writer.close();
            } catch (IOException ignored) {
                // The old handle is being replaced either way.
            }
            writer = null;
        }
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
        if (error == null) {
            log("ERROR: " + message);
            return;
        }
        String detail = error.getMessage() == null || error.getMessage().isBlank()
                ? error.getClass().getName()
                : error.getMessage();
        StringWriter stack = new StringWriter();
        error.printStackTrace(new PrintWriter(stack));
        log("ERROR: " + message + " - " + detail + System.lineSeparator() + stack);
    }

    public static synchronized void close() throws IOException {
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
            } finally {
                writer = null;
            }
        }
    }
}
