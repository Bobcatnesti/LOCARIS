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
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Thread-safe JSON and JSONL persistence for Single Mode. */
public class Storage implements RecordStore {
    public static final String EMPLOYEES = "employees.json";
    public static final String PATIENTS = "patients.json";
    public static final String FOLDERS = "folders.json";
    public static final String SHELVES = "shelves.json";
    public static final String LOGS = "logs.json";
    /** Pre-rename name of {@link #LOGS}; migrated into it by {@link #initialize()}. */
    public static final String LEGACY_TRANSACTIONS = "transactions.json";
    public static final String NOTIFICATIONS = "notifications.json";
    public static final String REQUESTS = "requests.json";
    public static final String AUDIT = "audit.jsonl";

    /** Newest snapshots kept in {@code backups/}; older ones are pruned at backup time. */
    private static final int MAX_BACKUP_SNAPSHOTS = 10;

    private final Path dataDirectory;
    private final ObjectMapper mapper;
    private final ObjectMapper eventMapper;

    /** Stamp-validated read cache: file mtime+size detect external edits between calls. */
    private record CachedList(List<?> records, String stamp) {
    }

    private final Map<String, CachedList> readCache = new HashMap<>();

    /**
     * Optimistic concurrency (G5a): stamp recorded at last read per file/path
     * on this instance; a write whose expected stamp no longer matches the
     * current file stamp fails loudly instead of silently overwriting
     * another instance's intervening write. Guarded by this instance's
     * synchronized methods. Writes with no prior read stay unconditional.
     */
    private final Map<String, String> lastReadStamps = new HashMap<>();
    private final Map<String, String> lastReadPathStamps = new HashMap<>();
    private int bulkDepth;
    private final java.util.Set<Path> bulkDirtyFiles = new java.util.HashSet<>();
    private final java.util.Set<Path> bulkDirtyDirs = new java.util.HashSet<>();

    public Storage(Path dataDirectory) {
        this.dataDirectory = dataDirectory.toAbsolutePath().normalize();
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .enable(SerializationFeature.INDENT_OUTPUT)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                // Tolerate unknown fields so newer/hand-edited JSON does not
                // make the whole store unreadable; writes emit only known fields.
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.eventMapper = this.mapper.copy().disable(SerializationFeature.INDENT_OUTPUT);
    }

    public synchronized void initialize() throws IOException {
        readCache.clear();
        Files.createDirectories(dataDirectory.resolve("records"));
        Files.createDirectories(dataDirectory.resolve("events"));
        Files.createDirectories(dataDirectory.resolve("logs"));
        Files.createDirectories(dataDirectory.resolve("backups"));
        Files.createDirectories(dataDirectory.resolve("config"));

        // Validate files that already exist instead of letting corrupt or
        // empty records fail later inside unrelated services. Zero-byte and
        // malformed files get a clear restore-from-backup instruction.
        // Validation is read-only and runs BEFORE backup(): a corrupt file
        // must fail launch without creating (and pruning to) a new snapshot,
        // so repeated failed launches cannot evict good snapshots.
        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, NOTIFICATIONS, REQUESTS,
                LEGACY_TRANSACTIONS)) {
            Path path = recordPath(file);
            if (Files.exists(path)) {
                validateRecordFile(path);
            }
        }

        // Preserve the previous on-disk shape before any new fields, indexes, or
        // migrations touch it. Fresh directories skip this step.
        if (List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, NOTIFICATIONS, REQUESTS,
                LEGACY_TRANSACTIONS).stream()
                .anyMatch(file -> Files.exists(recordPath(file)))) {
            backup();
        }

        migrateLegacyTransactions();

        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, NOTIFICATIONS, REQUESTS)) {
            ensureJsonArray(recordPath(file));
        }
        ensureJsonObject(dataDirectory.resolve("config/system.json"));
        ensureJsonObject(dataDirectory.resolve("config/policies.json"));
        if (Files.notExists(eventPath(AUDIT))) {
            Files.createFile(eventPath(AUDIT));
        }
    }

    /**
     * Migrates the pre-rename {@code transactions.json} into {@code logs.json}:
     * legacy-only is moved atomically; when both exist, legacy entries whose
     * id is absent from {@code logs.json} are merged in and the legacy file is
     * preserved as {@code transactions.json.migrated} (never silently dropped).
     * Runs after the startup backup, so the legacy shape is already snapshotted.
     */
    private void migrateLegacyTransactions() throws IOException {
        Path legacy = recordPath(LEGACY_TRANSACTIONS);
        if (Files.notExists(legacy)) {
            return;
        }
        Path current = recordPath(LOGS);
        if (Files.notExists(current)) {
            moveAtomic(legacy, current);
            syncDirectory(current.getParent());
            return;
        }
        JsonNode currentNode = read(current);
        JsonNode legacyNode = read(legacy);
        if (!currentNode.isArray() || !legacyNode.isArray()) {
            // Legacy keyed-object shape: leave the file in place (lossless)
            // rather than archiving entries we cannot merge by id.
            return;
        }
        ArrayNode merged = (ArrayNode) currentNode.deepCopy();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonNode entry : merged) {
            if (entry.isObject() && entry.hasNonNull("id")) {
                ids.add(entry.get("id").asText());
            }
        }
        boolean changed = false;
        for (JsonNode entry : legacyNode) {
            String id = entry.isObject() && entry.hasNonNull("id")
                    ? entry.get("id").asText() : null;
            if (id == null || ids.add(id)) {
                merged.add(entry.deepCopy());
                changed = true;
            }
        }
        if (changed) {
            write(current, merged);
        }
        Files.move(legacy, recordPath(LEGACY_TRANSACTIONS + ".migrated"),
                StandardCopyOption.REPLACE_EXISTING);
    }

    public Path getDataDirectory() {
        return dataDirectory;
    }

    public Path getPath(String directory, String filename) {
        Path resolved = dataDirectory.resolve(directory).resolve(filename).normalize();
        if (!resolved.startsWith(dataDirectory)) {
            throw new IllegalArgumentException("Path escapes the data directory: " + directory + "/" + filename);
        }
        return resolved;
    }

    private void validateRecordFile(Path path) throws IOException {
        if (Files.size(path) == 0) {
            throw new IOException("Record file is empty: " + path
                    + ". Restore it from the matching snapshot in backups/ before starting.");
        }
        JsonNode node;
        try {
            node = mapper.readTree(path.toFile());
        } catch (JsonProcessingException e) {
            throw new IOException("Record file contains invalid JSON: " + path
                    + ". Restore it from the matching snapshot in backups/ before starting.", e);
        }
        if (node == null || (!node.isArray() && !node.isObject())) {
            throw new IOException("Record file must contain a JSON array or object: " + path
                    + ". Restore it from the matching snapshot in backups/ before starting.");
        }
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
        // Track before parsing: a repair write after a failed parse must
        // be allowed to overwrite the exact content just observed.
        lastReadPathStamps.put(pathKey(path), pathStamp(path));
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
        Path path = recordPath(filename);
        String stamp = cacheStamp(path);
        // Track before reading/parsing: a failed read (corrupt copy) still
        // records the observed stamp, so an authoritative repair overwrite
        // (e.g. failover replication) is not wedged by its own OCC check.
        if (stamp != null) {
            lastReadStamps.put(filename, stamp);
        }
        String key = filename + "|" + type.getName();
        if (stamp != null) {
            CachedList cached = readCache.get(key);
            if (cached != null && cached.stamp.equals(stamp)) {
                lastReadStamps.put(filename, stamp);
                @SuppressWarnings("unchecked")
                List<T> hit = (List<T>) cached.records();
                return new ArrayList<>(hit);
            }
        }
        JsonNode root = read(path);
        if (root == null || root.isNull()) throw new IOException("Expected array or object in " + filename);
        List<T> result = new ArrayList<>();
        if (root.isArray()) {
            for (JsonNode node : root) {
                // Hand-edited files may contain JSON null elements; services
                // dereference every element, so drop them here instead.
                if (node.isNull()) {
                    continue;
                }
                T value = mapper.treeToValue(node, type);
                if (value != null) {
                    result.add(value);
                }
            }
        } else if (root.isObject()) {
            // Backwards compatibility with the original keyed-object storage format.
            try {
                for (var entry : root.properties()) {
                    if (entry.getValue().isNull()) {
                        continue;
                    }
                    T value = mapper.treeToValue(entry.getValue(), type);
                    if (value != null) {
                        result.add(value);
                    }
                }
            } catch (JsonProcessingException e) {
                throw new IOException("Invalid JSON record in " + filename, e);
            }
        } else {
            throw new IOException("Expected array or object in " + filename);
        }
        if (stamp != null) {
            // Null elements are filtered above, so the cached list never
            // hands services a null record to dereference.
            readCache.put(key, new CachedList(Collections.unmodifiableList(new ArrayList<>(result)), stamp));
            lastReadStamps.put(filename, stamp);
        }
        return result;
    }

    @Override
    public synchronized String recordStamp(String filename) {
        return cacheStamp(recordPath(filename));
    }

    private static String cacheStamp(Path path) {
        if (Files.notExists(path)) {
            return "";
        }
        try {
            return Files.getLastModifiedTime(path) + "|" + Files.size(path);
        } catch (IOException e) {
            return null;
        }
    }

    public synchronized <T> void writeList(String filename, List<T> records) throws IOException {
        checkUnchangedList(filename);
        ArrayNode array = mapper.createArrayNode();
        for (T record : records) {
            array.addPOJO(record);
        }
        write(recordPath(filename), array);
        readCache.keySet().removeIf(key -> key.startsWith(filename + "|"));
        trackStampAfterWrite(filename);
    }

    /** Fails loudly when another instance changed {@code filename} since this instance read it. */
    private void checkUnchangedList(String filename) throws IOException {
        String expected = lastReadStamps.get(filename);
        if (expected == null) {
            return;
        }
        String current = recordStamp(filename);
        if (current != null && !expected.equals(current)) {
            throw new IOException("Concurrent modification of " + filename
                    + ": another instance changed it since it was read (expected stamp "
                    + expected + ", current " + current + "). Re-read and retry.");
        }
    }

    private void trackStampAfterWrite(String filename) {
        String stamp = recordStamp(filename);
        if (stamp != null) {
            lastReadStamps.put(filename, stamp);
        }
    }

    private static String pathKey(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    /**
     * Defers fsyncs until {@link #endBulkLoad()}, which flushes every file
     * and directory written during the bulk load. Used by demo seeding,
     * which performs hundreds of writes whose intermediate states do not
     * need power-loss durability (the dataset is regenerable), while
     * atomic temp-file moves still protect against torn files throughout.
     * Only for the instance-lock-holding seeder: other writers on the same
     * Storage instance during a bulk load share the deferral.
     */
    public synchronized void beginBulkLoad() {
        bulkDepth++;
    }

    public synchronized void endBulkLoad() {
        if (bulkDepth > 0) {
            bulkDepth--;
        }
        if (bulkDepth == 0 && (!bulkDirtyFiles.isEmpty() || !bulkDirtyDirs.isEmpty())) {
            // Untrack each path only after its sync succeeds, so a failed
            // flush stays tracked for the next endBulkLoad() call.
            for (Path file : new ArrayList<>(bulkDirtyFiles)) {
                try {
                    syncFile(file);
                    bulkDirtyFiles.remove(file);
                } catch (Exception ignored) {
                    // Best-effort flush at seed end; the data is regenerable.
                }
            }
            for (Path dir : new ArrayList<>(bulkDirtyDirs)) {
                syncDirectory(dir);
                bulkDirtyDirs.remove(dir);
            }
        }
    }

    public synchronized void write(Path path, JsonNode data) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            mapper.writeValue(temporary.toFile(), data);
            // Flush the temp file (and its directory entry after the move) so
            // an acknowledged write survives a power loss, not just a crash.
            // Bulk loads (demo seeding) defer the syncs; see beginBulkLoad.
            if (bulkDepth == 0) {
                syncFile(temporary);
            }
            moveAtomic(temporary, path);
            if (bulkDepth == 0) {
                syncDirectory(path.getParent());
            } else {
                bulkDirtyFiles.add(path);
                if (path.getParent() != null) {
                    bulkDirtyDirs.add(path.getParent());
                }
            }
            if (path.getFileName() != null) {
                readCache.keySet().removeIf(key -> key.startsWith(path.getFileName() + "|"));
            }
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Cleanup must never mask the real write failure.
            }
        }
    }

    private static void moveAtomic(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void syncFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private static void syncDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Some platforms cannot fsync directories; the file sync above
            // still guarantees the file contents themselves.
        }
    }

    @Override
    public synchronized void appendEvent(java.util.Map<String, String> event) throws IOException {
        ObjectNode object = mapper.createObjectNode();
        event.forEach(object::put);
        appendEvent(object);
    }

    public synchronized void appendEvent(JsonNode event) throws IOException {
        byte[] line = (eventMapper.writeValueAsString(event) + System.lineSeparator())
                .getBytes(StandardCharsets.UTF_8);
        writeAuditLines(line);
    }

    /** Appends many audit events with one channel open/write (batch seeding writes thousands). */
    @Override
    public synchronized void appendEvents(java.util.Collection<? extends java.util.Map<String, String>> events)
            throws IOException {
        if (events == null || events.isEmpty()) {
            return;
        }
        StringBuilder batch = new StringBuilder();
        for (var event : events) {
            ObjectNode node = mapper.createObjectNode();
            event.forEach(node::put);
            batch.append(eventMapper.writeValueAsString(node)).append(System.lineSeparator());
        }
        writeAuditLines(batch.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void writeAuditLines(byte[] bytes) throws IOException {
        Files.createDirectories(eventPath(AUDIT).getParent());
        try (FileChannel channel = FileChannel.open(eventPath(AUDIT),
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            truncateTornAuditTail(channel);
            channel.position(channel.size());
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            if (bulkDepth == 0) {
                channel.force(true);
            } else {
                bulkDirtyFiles.add(eventPath(AUDIT));
                bulkDirtyDirs.add(eventPath(AUDIT).getParent());
            }
        }
    }

    /**
     * Torn-tail repair (audit C1): a crash/power-loss mid-append can
     * leave a partial final line without its newline. That fragment was
     * never a complete event, so truncate it back to the last newline
     * before appending — appending directly would merge the next event
     * into the fragment (silently losing it) and eventually poison the
     * whole log as a corrupt mid-file line.
     */
    private static void truncateTornAuditTail(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size == 0) {
            return;
        }
        long position = size;
        while (position > 0) {
            long chunkStart = Math.max(0, position - 8192);
            int length = (int) (position - chunkStart);
            ByteBuffer buffer = ByteBuffer.allocate(length);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, chunkStart + buffer.position()) < 0) {
                    break;
                }
            }
            byte[] chunk = buffer.array();
            for (int i = length - 1; i >= 0; i--) {
                if (chunk[i] == (byte) '\n') {
                    if (chunkStart + i + 1 < size) {
                        channel.truncate(chunkStart + i + 1);
                    }
                    return;
                }
            }
            position = chunkStart;
        }
        channel.truncate(0);
    }

    public synchronized List<JsonNode> readEvents() throws IOException {
        if (Files.notExists(eventPath(AUDIT))) {
            return Collections.emptyList();
        }
        // Split the raw bytes into physical lines first (on \n, \r\n, or lone
        // \r, exactly as BufferedReader.readLine did; 0x0A/0x0D never occur
        // inside a multi-byte UTF-8 sequence, so byte-level splitting is
        // safe), then decode EACH line independently with a STRICT decoder.
        // A crash-torn final append may split a multi-byte character: that
        // undecodable segment is isolated to the last line and tolerated
        // below like other torn lines. A whole-file lenient (REPLACE)
        // decode must not be used: it would silently turn mid-file in-string
        // byte corruption into U+FFFD while leaving valid JSON, mangling
        // content with no error.
        byte[] raw = Files.readAllBytes(eventPath(AUDIT));
        List<byte[]> segments = new ArrayList<>();
        int segmentStart = 0;
        for (int i = 0; i < raw.length; i++) {
            byte b = raw[i];
            if (b == '\n' || b == '\r') {
                segments.add(Arrays.copyOfRange(raw, segmentStart, i));
                if (b == '\r' && i + 1 < raw.length && raw[i + 1] == '\n') {
                    i++;
                }
                segmentStart = i + 1;
            }
        }
        // A trailing terminator yields no phantom final line (readLine
        // semantics); a final unterminated segment is a line.
        if (segmentStart < raw.length) {
            segments.add(Arrays.copyOfRange(raw, segmentStart, raw.length));
        }
        // Decode strictly (REPORT) per segment. An undecodable segment
        // cannot be judged blank, so it is kept as null here and treated as
        // non-blank content when finding the last non-blank line below.
        List<String> lines = new ArrayList<>(segments.size());
        List<CharacterCodingException> decodeErrors = new ArrayList<>(segments.size());
        for (byte[] segment : segments) {
            try {
                String decoded = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(segment))
                        .toString();
                lines.add(decoded);
                decodeErrors.add(null);
            } catch (CharacterCodingException undecodable) {
                lines.add(null);
                decodeErrors.add(undecodable);
            }
        }
        // Only the last non-blank line may be a torn append (crash or full
        // disk mid-append leaves one truncated final line); a malformed
        // line anywhere earlier is real corruption and must fail loudly.
        int lastNonBlank = -1;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i);
            if (line == null || !line.isBlank()) {
                lastNonBlank = i;
                break;
            }
        }
        List<JsonNode> events = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null) {
                if (i == lastNonBlank) {
                    // Byte-torn final append: skip it like a torn JSON line.
                    continue;
                }
                throw new IOException("Invalid UTF-8 on line " + (i + 1) + " of " + eventPath(AUDIT),
                        decodeErrors.get(i));
            }
            if (line.isBlank()) {
                continue;
            }
            try {
                events.add(mapper.readTree(line));
            } catch (JsonProcessingException tornLine) {
                if (i == lastNonBlank) {
                    // A crash or full disk mid-append can leave one truncated
                    // final line. Skip it instead of losing the whole audit log.
                    continue;
                }
                throw new IOException("Invalid JSON on line " + (i + 1) + " of " + eventPath(AUDIT), tornLine);
            }
        }
        return events;
    }

    public synchronized void backup() throws IOException {
        Path backupDir = dataDirectory.resolve("backups");
        Files.createDirectories(backupDir);
        // Optimization (G6d): when the newest complete snapshot already
        // holds byte-identical content, copying+fsyncing it again is pure
        // startup/shutdown latency. Hash comparison is far cheaper than
        // copy+sync+move, and the snapshot is only skipped when every
        // source matches (presence and bytes).
        if (unchangedSinceLatestCompleteBackup(backupDir)) {
            pruneBackups(backupDir);
            return;
        }
        // Random suffix keeps same-tick snapshots distinct; the ".complete"
        // marker is written last so a partial snapshot is recognizable.
        String stamp = java.time.LocalDateTime.now().toString().replace(':', '-')
                + "-" + UUID.randomUUID().toString().substring(0, 8);
        List<Path> sources = new ArrayList<>();
        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, NOTIFICATIONS, REQUESTS,
                LEGACY_TRANSACTIONS)) {
            sources.add(recordPath(file));
        }
        sources.add(eventPath(AUDIT));
        sources.add(dataDirectory.resolve("config/system.json"));
        sources.add(dataDirectory.resolve("config/policies.json"));
        for (Path source : sources) {
            if (Files.exists(source)) {
                Path target = backupDir.resolve(stamp + "-" + source.getFileName());
                Path temporary = Files.createTempFile(backupDir, stamp, ".tmp");
                try {
                    Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
                    syncFile(temporary);
                    moveAtomic(temporary, target);
                } finally {
                    try {
                        Files.deleteIfExists(temporary);
                    } catch (IOException ignored) {
                        // See write(): cleanup must not mask the real failure.
                    }
                }
            }
        }
        Files.createFile(backupDir.resolve(stamp + ".complete"));
        syncDirectory(backupDir);
        pruneBackups(backupDir);
    }

    private boolean unchangedSinceLatestCompleteBackup(Path backupDir) throws IOException {
        String latestStamp = null;
        try (var stream = Files.list(backupDir)) {
            for (Path file : stream.toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".complete")) {
                    String stamp = name.substring(0, name.length() - ".complete".length());
                    if (latestStamp == null || stamp.compareTo(latestStamp) > 0) {
                        latestStamp = stamp;
                    }
                }
            }
        }
        if (latestStamp == null) {
            return false;
        }
        List<Path> sources = new ArrayList<>();
        for (String file : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, NOTIFICATIONS, REQUESTS,
                LEGACY_TRANSACTIONS)) {
            sources.add(recordPath(file));
        }
        sources.add(eventPath(AUDIT));
        sources.add(dataDirectory.resolve("config/system.json"));
        sources.add(dataDirectory.resolve("config/policies.json"));
        for (Path source : sources) {
            Path snapshot = backupDir.resolve(latestStamp + "-" + source.getFileName());
            boolean currentExists = Files.exists(source);
            if (currentExists != Files.exists(snapshot)) {
                return false;
            }
            if (currentExists && !contentEqual(source, snapshot)) {
                return false;
            }
        }
        return true;
    }

    private static boolean contentEqual(Path a, Path b) throws IOException {
        if (Files.size(a) != Files.size(b)) {
            return false;
        }
        return sha256(a).equals(sha256(b));
    }

    private static String sha256(Path file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    /** Keeps the newest {@link #MAX_BACKUP_SNAPSHOTS} snapshots and deletes older file sets. */
    private void pruneBackups(Path backupDir) throws IOException {
        List<Path> files;
        try (var stream = Files.list(backupDir)) {
            files = stream.filter(Files::isRegularFile).toList();
        }
        // Leftover temps from a killed backup are not snapshots: delete
        // them best-effort and never let them consume a keep-slot
        // (their fallback stamp is the unique temp filename).
        for (Path file : files) {
            if (file.getFileName().toString().endsWith(".tmp")) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // Pruning is best-effort housekeeping.
                }
            }
        }
        files = files.stream()
                .filter(file -> !file.getFileName().toString().endsWith(".tmp"))
                .toList();
        java.util.Set<String> stamps = new java.util.TreeSet<>(java.util.Comparator.reverseOrder());
        for (Path file : files) {
            stamps.add(backupStamp(file.getFileName().toString()));
        }
        java.util.Set<String> keep = new java.util.HashSet<>();
        int kept = 0;
        for (String stamp : stamps) {
            if (kept++ >= MAX_BACKUP_SNAPSHOTS) {
                break;
            }
            keep.add(stamp);
        }
        for (Path file : files) {
            if (!keep.contains(backupStamp(file.getFileName().toString()))) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // Pruning is best-effort housekeeping.
                }
            }
        }
    }

    private static String backupStamp(String fileName) {
        if (fileName.endsWith(".complete")) {
            return fileName.substring(0, fileName.length() - ".complete".length());
        }
        for (String known : List.of(EMPLOYEES, PATIENTS, FOLDERS, SHELVES, LOGS, LEGACY_TRANSACTIONS,
                NOTIFICATIONS, REQUESTS, AUDIT, "system.json", "policies.json")) {
            String suffix = "-" + known;
            if (fileName.endsWith(suffix)) {
                return fileName.substring(0, fileName.length() - suffix.length());
            }
        }
        return fileName;
    }

    /** Returns a copy so callers cannot reconfigure the shared internal mapper. */
    public ObjectMapper getMapper() {
        return mapper.copy();
    }

    @Override
    public synchronized JsonNode readJson(Path path) throws IOException {
        lastReadPathStamps.put(pathKey(path), pathStamp(path));
        return read(path);
    }

    @Override
    public synchronized void writeJson(Path path, JsonNode data) throws IOException {
        String expected = lastReadPathStamps.get(pathKey(path));
        if (expected != null) {
            String current = pathStamp(path);
            // Absent file (stamp "") has nothing to lose: recreation wins.
            if (!current.isEmpty() && !expected.equals(current)) {
                throw new IOException("Concurrent modification of " + pathKey(path)
                        + ": another instance changed it since it was read (expected stamp "
                        + expected + ", current " + current + "). Re-read and retry.");
            }
        }
        write(path, data);
        lastReadPathStamps.put(pathKey(path), pathStamp(path));
    }

    @Override
    public Path resolvePath(String directory, String filename) {
        return getPath(directory, filename);
    }

    @Override
    public ObjectMapper mapper() {
        return getMapper();
    }

    @Override
    public String pathStamp(Path path) {
        try {
            return java.nio.file.Files.getLastModifiedTime(path) + "|" + Files.size(path);
        } catch (IOException e) {
            return "";
        }
    }

}
