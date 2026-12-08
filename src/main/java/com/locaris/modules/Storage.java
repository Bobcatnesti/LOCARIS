
package com.locaris.modules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

public class Storage {

    private final Path dataDirectory;
    private final ObjectMapper mapper;

    public Storage(Path dataDirectory) {
        this.dataDirectory = dataDirectory;

        this.mapper = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    // Default storage location
    public Storage() {
        this(Path.of("data"));
    }

    // Initialize storage structure
    public void initialize() throws IOException {

        Path records = dataDirectory.resolve("records");
        Path events = dataDirectory.resolve("events");
        Path logs = dataDirectory.resolve("logs");
        Path backups = dataDirectory.resolve("backups");
        Path config = dataDirectory.resolve("config");

        Files.createDirectories(records);
        Files.createDirectories(events);
        Files.createDirectories(logs);
        Files.createDirectories(backups);
        Files.createDirectories(config);

        // Default JSON record files
        String[] recordFiles = {
                "employees.json",
                "patients.json",
                "folders.json",
                "shelves.json",
                "transactions.json",
                "transfers.json",
                "requests.json",
                "reminders.json",
                "investigations.json",
                "archives.json"
        };

        for (String filename : recordFiles) {
            ensureJsonObject(records.resolve(filename));
        }

        // Default configuration files
        ensureJsonObject(config.resolve("system.json"));
        ensureJsonObject(config.resolve("policies.json"));

        // Audit event file
        Path audit = events.resolve("audit.jsonl");

        if (Files.notExists(audit)) {
            Files.createFile(audit);
        }
    }

    // Get a storage path
    public Path getPath(String directory, String filename) {
        return dataDirectory.resolve(directory).resolve(filename);
    }

    // Check if a file exists
    public boolean exists(Path path) {
        return Files.exists(path);
    }

    // Create directory
    public void createDirectory(Path path) throws IOException {
        Files.createDirectories(path);
    }

    // Create an empty JSON object if the file does not exist
    public void ensureJsonObject(Path path) throws IOException {

        Files.createDirectories(path.getParent());

        if (Files.notExists(path)) {
            write(path, mapper.createObjectNode());
        }
    }

    // Read JSON
    public JsonNode read(Path path) throws IOException {

        if (Files.notExists(path)) {
            throw new IOException("Storage file does not exist: " + path);
        }

        return mapper.readTree(path.toFile());
    }

    // Read JSON as an object
    public ObjectNode readObject(Path path) throws IOException {

        JsonNode node = read(path);

        if (!node.isObject()) {
            throw new IOException("Expected JSON object: " + path);
        }

        return (ObjectNode) node;
    }

    // Read JSON as an array
    public JsonNode readArray(Path path) throws IOException {

        JsonNode node = read(path);

        if (!node.isArray()) {
            throw new IOException("Expected JSON array: " + path);
        }

        return node;
    }

    // Find a record using its root key
    public JsonNode find(Path path, String key) throws IOException {
        return readObject(path).get(key);
    }

    // Search JSON records by text
    public List<JsonNode> search(Path path, String query) throws IOException {

        List<JsonNode> results = new ArrayList<>();

        JsonNode root = read(path);

        if (root.isObject()) {
            root.fields().forEachRemaining(entry -> {
                if (containsText(entry.getValue(), query)) {
                    results.add(entry.getValue());
                }
            });
        } else if (root.isArray()) {
            root.forEach(record -> {
                if (containsText(record, query)) {
                    results.add(record);
                }
            });
        }

        return results;
    }

    // Recursive text search
    private boolean containsText(JsonNode node, String query) {

        if (node.isValueNode()) {
            return node.asText()
                    .toLowerCase()
                    .contains(query.toLowerCase());
        }

        if (node.isContainerNode()) {
            for (JsonNode child : node) {
                if (containsText(child, query)) {
                    return true;
                }
            }
        }

        return false;
    }

    // Write or replace JSON file
    public void write(Path path, JsonNode data) throws IOException {

        Files.createDirectories(path.getParent());

        Path temporary = Files.createTempFile(
                path.getParent(),
                path.getFileName().toString(),
                ".tmp"
        );

        try {
            mapper.writeValue(temporary.toFile(), data);

            try {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.REPLACE_EXISTING
                );
            }

        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    // Add or update a record using its key
    public void upsert(
            Path path,
            String key,
            JsonNode record
    ) throws IOException {

        ObjectNode root = readObject(path);

        root.set(key, record);

        write(path, root);
    }

    // Delete a record using its key
    public boolean delete(Path path, String key) throws IOException {

        ObjectNode root = readObject(path);

        if (!root.has(key)) {
            return false;
        }

        root.remove(key);
        write(path, root);

        return true;
    }

    // Append an event to a JSONL file
    public void appendEvent(Path path, JsonNode event) throws IOException {

        Files.createDirectories(path.getParent());

        String json = mapper.writeValueAsString(event)
                + System.lineSeparator();

        Files.writeString(
                path,
                json,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        );
    }

    // Access ObjectMapper when needed
    public ObjectMapper getMapper() {
        return mapper;
    }
}