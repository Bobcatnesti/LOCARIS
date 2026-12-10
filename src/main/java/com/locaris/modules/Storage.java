package com.locaris.modules;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.locaris.storage.RecordStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Thread-safe JSON and JSONL persistence for Single Mode. */
public class Storage implements RecordStore {
    public static final String EMPLOYEES = "employees.json";
    public static final String PATIENTS = "patients.json";
    public static final String FOLDERS = "folders.json";
    public static final String SHELVES = "shelves.json";
    public static final String TRANSACTIONS = "transactions.json";
    public static final String NOTIFICATIONS = "notifications.json";
    public static final String REQUESTS = "requests.json";
    public static final String AUDIT = "audit.jsonl";

    private final Path dataDirectory;
    private final ObjectMapper mapper;

    public Storage(Path dataDirectory) {
        this.dataDirectory = dataDirectory.toAbsolutePath().normalize();
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .enable(SerializationFeature.INDENT_OUTPUT)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                // Tolerate unknown fields so newer/hand-edited JSON does not
                // make the whole store unreadable; writes emit only known fields.
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public Storage() {
        this(Path.of("data"));
    }

    public synchronized void initialize() throws IOException {
        Files.createDirectories(dataDirectory.resolve("records"));
        Files.createDirectories(dataDirectory.resolve("events"));
        Files.createDirectories(dataDirectory.resolve("logs"));
        Files.createDirectories(dataDirectory.resolve("backups"));
        Files.createDirectories(dataDirectory.resolve("config"));

        // Preserve the previous on-disk shape before any new fields, indexes, or
        // migrations touch it. Fresh directories skip this step.
        if (List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, TRANSACTIONS, NOTIFICATIONS, REQUESTS).stream()
                .anyMatch(file -> Files.exists(recordPath(file)))) {
            backup();
        }

        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, TRANSACTIONS, NOTIFICATIONS, REQUESTS)) {
            ensureJsonArray(recordPath(file));
        }
        ensureJsonObject(dataDirectory.resolve("config/system.json"));
        ensureJsonObject(dataDirectory.resolve("config/policies.json"));
        Files.createDirectories(dataDirectory.resolve("events"));
        if (Files.notExists(eventPath(AUDIT))) {
            Files.createFile(eventPath(AUDIT));
        }
    }

    public Path getDataDirectory() {
        return dataDirectory;
    }

    public Path getPath(String directory, String filename) {
        return dataDirectory.resolve(directory).resolve(filename);
    }

    public Path recordPath(String filename) {
        return getPath("records", filename);
    }

    public Path eventPath(String filename) {
        return getPath("events", filename);
    }

    public boolean exists(Path path) {
        return Files.exists(path);
    }

    public void createDirectory(Path path) throws IOException {
        Files.createDirectories(path);
    }

    public synchronized void ensureJsonArray(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        if (Files.notExists(path)) {
            write(path, mapper.createArrayNode());
        }
    }

    public synchronized void ensureJsonObject(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        if (Files.notExists(path)) {
            write(path, mapper.createObjectNode());
        }
    }

    public synchronized JsonNode read(Path path) throws IOException {
        if (Files.notExists(path)) {
            return mapper.createArrayNode();
        }
        if (Files.size(path) == 0) {
            throw new IOException("Empty JSON file: " + path);
        }
        JsonNode node = mapper.readTree(path.toFile());
        if (node == null) {
            throw new IOException("Empty JSON document: " + path);
        }
        return node;
    }

    public synchronized ObjectNode readObject(Path path) throws IOException {
        JsonNode node = read(path);
        if (!node.isObject()) {
            throw new IOException("Expected JSON object: " + path);
        }
        return (ObjectNode) node;
    }

    public synchronized JsonNode readArray(Path path) throws IOException {
        JsonNode node = read(path);
        if (!node.isArray()) {
            throw new IOException("Expected JSON array: " + path);
        }
        return node;
    }

    public synchronized <T> List<T> readList(String filename, Class<T> type) throws IOException {
        JsonNode root = read(recordPath(filename));
        if (root == null || root.isNull()) throw new IOException("Expected array or object in " + filename);
        List<T> result = new ArrayList<>();
        if (root.isArray()) {
            for (JsonNode node : root) {
                result.add(mapper.treeToValue(node, type));
            }
        } else if (root.isObject()) {
            // Backwards compatibility with the original keyed-object storage format.
            try {
                for (var entry : root.properties()) {
                    result.add(mapper.treeToValue(entry.getValue(), type));
                }
            } catch (JsonProcessingException e) {
                throw new IOException("Invalid JSON record in " + filename, e);
            }
        } else {
            throw new IOException("Expected array or object in " + filename);
        }
        return result;
    }

    public synchronized <T> void writeList(String filename, List<T> records) throws IOException {
        ArrayNode array = mapper.createArrayNode();
        for (T record : records) {
            array.addPOJO(record);
        }
        write(recordPath(filename), array);
    }

    public synchronized void write(Path path, JsonNode data) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            mapper.writeValue(temporary.toFile(), data);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public synchronized void appendEvent(java.util.Map<String, String> event) throws IOException {
        ObjectNode object = mapper.createObjectNode();
        event.forEach(object::put);
        appendEvent(object);
    }

    public synchronized void appendEvent(JsonNode event) throws IOException {
        Files.createDirectories(eventPath(AUDIT).getParent());
        ObjectMapper eventMapper = mapper.copy().disable(SerializationFeature.INDENT_OUTPUT);
        Files.writeString(eventPath(AUDIT), eventMapper.writeValueAsString(event) + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public synchronized List<JsonNode> readEvents() throws IOException {
        if (Files.notExists(eventPath(AUDIT))) {
            return Collections.emptyList();
        }
        List<JsonNode> events = new ArrayList<>();
        for (String line : Files.readAllLines(eventPath(AUDIT), StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                events.add(mapper.readTree(line));
            }
        }
        return events;
    }

    public synchronized void backup() throws IOException {
        Path backupDir = dataDirectory.resolve("backups");
        Files.createDirectories(backupDir);
        String stamp = java.time.LocalDateTime.now().toString().replace(':', '-');
        List<Path> sources = new ArrayList<>();
        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, TRANSACTIONS, NOTIFICATIONS, REQUESTS)) {
            sources.add(recordPath(file));
        }
        sources.add(eventPath(AUDIT));
        sources.add(dataDirectory.resolve("config/system.json"));
        sources.add(dataDirectory.resolve("config/policies.json"));
        for (Path source : sources) {
            if (Files.exists(source)) {
                Files.copy(source, backupDir.resolve(stamp + "-" + source.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    public ObjectMapper getMapper() {
        return mapper;
    }

}
