package com.locaris.modules;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;

public class Logs {
    private static BufferedWriter writer;

    public static void initialize(Path logPath) throws IOException {
        Files.createDirectories(logPath.getParent());

        writer = Files.newBufferedWriter(
            logPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND
        );

        Logs.log("LOCARIS Logs initialized.");
    }

    public static void log(String message) {
        String entry = "[" + LocalDateTime.now() + "] " + message;

        System.out.println(entry);

        try {
            writer.write(entry);
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            System.err.println("Failed to write log: " + e.getMessage());
        }
    }

    public static void close() throws IOException {
        if (writer != null) {
            writer.flush();
            writer.close();
            writer = null;
        }
    }
}
