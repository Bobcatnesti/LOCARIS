package com.locaris.sync.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.Config;
import com.locaris.modules.LocarisApplication;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;

/**
 * Centralized master (Phase 7): serves {@link RemoteRecordStore} requests
 * against one authoritative local {@link Storage}. Newline-delimited JSON
 * wire protocol ({@code {op, file/dir/name, body}} →
 * {@code {ok, body/stamp | error}}). One daemon thread per client.
 * Automatic failover lives in {@link FailoverService}: this server
 * carries the current election role/epoch (reported in the hello body
 * and the {@code election} op) so clients can fence a stale ex-master.
 */
public final class CentralServer implements AutoCloseable {
    private final RecordStore store;
    /**
     * Monitor for conditional check+write atomicity: the delegate Storage
     * behind a JGitRecordStore (its file ops synchronize there), else the
     * store itself. NOT the wrapper held across JGit network syncs.
     */
    private final Object writeLock;
    private final Path lockDirectory;
    private final boolean acquireInstanceLock;
    private final InetAddress bind;
    private final int requestedPort;
    private final String expectedTokenHash;
    private final javax.net.ssl.SSLServerSocketFactory tlsFactory;
    private final boolean allowPlaintext;
    private final ObjectMapper mapper = new ObjectMapper();
    private ServerSocket serverSocket;
    private ExecutorService connections;
    private Thread acceptThread;
    private volatile boolean running;
    private volatile String electionRole = "leader";
    private volatile long electionEpoch;
    private final java.util.Set<Socket> clients = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private LocarisApplication.InstanceLock instanceLock;

    public CentralServer(Storage storage, InetAddress bind, int port) {
        this(storage, bind, port, null);
    }

    /** @param masterToken shared token (null/blank = loopback-only no-auth mode). */
    public CentralServer(Storage storage, InetAddress bind, int port, String masterToken) {
        this(storage, bind, port, masterToken, null, bind.isLoopbackAddress());
    }

    public CentralServer(Storage storage, InetAddress bind, int port, String masterToken,
                         javax.net.ssl.SSLServerSocketFactory tlsFactory, boolean allowPlaintext) {
        this((RecordStore) storage, storage.getDataDirectory(), bind, port, masterToken,
                tlsFactory, allowPlaintext, true);
    }

    /**
     * RecordStore-backed server (shared-owner loopback service): when
     * {@code acquireInstanceLock} is false the caller already holds the
     * data-directory lock (local owner process), so no second lock is taken.
     */
    public CentralServer(RecordStore store, Path lockDirectory, InetAddress bind, int port,
                         String masterToken, javax.net.ssl.SSLServerSocketFactory tlsFactory,
                         boolean allowPlaintext, boolean acquireInstanceLock) {
        this.store = store;
        this.writeLock = store instanceof com.locaris.sync.jgit.JGitRecordStore jgit
                ? jgit.delegate() : store;
        this.lockDirectory = lockDirectory;
        this.acquireInstanceLock = acquireInstanceLock;
        this.bind = bind;
        this.requestedPort = port;
        this.expectedTokenHash = masterToken == null || masterToken.isBlank()
                ? null : RemoteRecordStore.sha256Hex(masterToken.trim());
        this.tlsFactory = tlsFactory;
        this.allowPlaintext = allowPlaintext;
    }

    /** Builds a master TLS factory from a JKS/PKCS12 keystore (B3). */
    static javax.net.ssl.SSLServerSocketFactory serverTlsFactory(Path keystore, String password)
            throws IOException {
        try {
            java.security.KeyStore ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
            try (var in = java.nio.file.Files.newInputStream(keystore)) {
                ks.load(in, password.toCharArray());
            }
            var kmf = javax.net.ssl.KeyManagerFactory.getInstance(
                    javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, password.toCharArray());
            var context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);
            return context.getServerSocketFactory();
        } catch (Exception failure) {
            if (failure instanceof IOException io) {
                throw io;
            }
            throw new IOException("Failed to build TLS server factory from " + keystore
                    + ": " + failure.getMessage(), failure);
        }
    }

    /** Blocking master entry point used by {@code nodes.Centralized} in master role. */
    public static void start(Config config) throws IOException {
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();
        InetAddress bind = InetAddress.getByName(config.nodeIp);
        javax.net.ssl.SSLServerSocketFactory tlsFactory = config.tlsKeystore.isBlank() ? null
                : serverTlsFactory(Path.of(config.tlsKeystore), config.tlsKeystorePassword);
        try (CentralServer server = new CentralServer(
                storage, bind, config.nodePort, config.masterToken, tlsFactory, config.allowPlaintext)) {
            server.start();
            Logs.log("Centralized master listening on " + config.nodeIp + ":" + server.port()
                    + " (data " + config.dataDirectory() + ")");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                try {
                    storage.backup();
                } catch (IOException backupFailure) {
                    Logs.error("Centralized master shutdown backup failed", backupFailure);
                }
            }, "locaris-central-shutdown"));
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        // B2: a non-loopback master must require a token; loopback
        // without one is a loudly-logged development posture only.
        if (expectedTokenHash == null && !bind.isLoopbackAddress()) {
            throw new IOException("LOCARIS_MASTER_TOKEN is required for a non-loopback "
                    + "centralized master (bind " + bind.getHostAddress() + ").");
        }
        if (expectedTokenHash == null) {
            Logs.log("WARNING: Centralized master running WITHOUT a token on loopback only; "
                    + "set LOCARIS_MASTER_TOKEN before exposing this port.");
        }
        // B3: plaintext is loopback-only unless explicitly acknowledged.
        if (tlsFactory == null && !bind.isLoopbackAddress() && !allowPlaintext) {
            throw new IOException("TLS (LOCARIS_TLS_KEYSTORE) or explicit "
                    + "LOCARIS_ALLOW_PLAINTEXT=true is required for a non-loopback "
                    + "centralized master (bind " + bind.getHostAddress() + ").");
        }
        if (tlsFactory == null && allowPlaintext && !bind.isLoopbackAddress()) {
            Logs.log("WARNING: Centralized master running in PLAINTEXT on a non-loopback "
                    + "address by explicit acknowledgement (LOCARIS_ALLOW_PLAINTEXT).");
        }
        // One master per data directory (S2): without this, two masters
        // on different ports would race whole-file writes. The shared
        // local owner skips this: its caller already holds the lock.
        if (acquireInstanceLock) {
            instanceLock = LocarisApplication.acquireSingleInstanceLock(lockDirectory);
        }
        try {
            serverSocket = tlsFactory != null
                    ? tlsFactory.createServerSocket(requestedPort, 50, bind)
                    : new ServerSocket(requestedPort, 50, bind);
        } catch (IOException bindFailure) {
            try {
                if (instanceLock != null) {
                    instanceLock.close();
                }
            } catch (IOException ignored) {
                // Binding already failed; the lock close is best-effort.
            }
            instanceLock = null;
            throw bindFailure;
        }
        running = true;
        // Bounded pool (B1): a connection flood queues/rejects instead of
        // growing threads without limit; rejection surfaces as a closed
        // client, handled in acceptLoop.
        connections = new java.util.concurrent.ThreadPoolExecutor(
                16, 16, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(64),
                runnable -> {
                    Thread thread = new Thread(runnable, "locaris-central-client");
                    thread.setDaemon(true);
                    return thread;
                });
        acceptThread = new Thread(this::acceptLoop, "locaris-central-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int port() {
        return serverSocket == null ? requestedPort : serverSocket.getLocalPort();
    }

    /** Records this master's election state (set by {@link FailoverService}; default leader/epoch 0). */
    public void setElection(String role, long epoch) {
        this.electionRole = role;
        this.electionEpoch = epoch;
    }

    public String electionRole() {
        return electionRole;
    }

    public long electionEpoch() {
        return electionEpoch;
    }

    private ObjectNode electionBody() {
        ObjectNode body = mapper.createObjectNode();
        body.put("role", electionRole);
        body.put("epoch", electionEpoch);
        return body;
    }

    private void acceptLoop() {
        while (running) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (IOException e) {
                if (!running || serverSocket.isClosed()) {
                    return;
                }
                // Transient accept failures (e.g. FD exhaustion) must not
                // permanently kill the only accept thread.
                Logs.error("Centralized accept failed (continuing)", e);
                continue;
            }
            clients.add(client);
            try {
                connections.submit(() -> handle(client));
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                clients.remove(client);
                try {
                    client.close();
                } catch (IOException ignored) {
                    // Closing anyway.
                }
                if (running) {
                    Logs.error("Centralized client rejected (executor shutting down)", rejected);
                }
            }
        }
    }

    /** Upper bound for one request line; whole-list JSON for large installs fits well under this. */
    static final int MAX_LINE_CHARS = 64 * 1024 * 1024;

    /**
     * Reads one line with a hard memory bound: beyond {@code maxChars}
     * the rest of the line is drained (discarded) and an IOException is
     * thrown, so an unauthenticated client cannot exhaust memory with a
     * single endless line (audit suspected #4).
     */
    static String readLineCapped(BufferedReader in, int maxChars) throws IOException {
        // Char-by-char one-shot helper (tests): reads exactly to the
        // newline, preserving any pipelined remainder in the caller's
        // reader. Connection handling uses the persistent LineReader.
        StringBuilder line = new StringBuilder();
        boolean overflow = false;
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c == '\r') {
                continue;
            }
            if (line.length() < maxChars) {
                line.append((char) c);
            } else {
                overflow = true;
            }
        }
        if (c == -1 && line.isEmpty() && !overflow) {
            return null;
        }
        if (overflow) {
            throw new IOException("Centralized request line exceeds " + maxChars + " characters");
        }
        return line.toString();
    }

    /**
     * Chunked line reader (G6d optimization): bulk-decodes through the
     * BufferedReader in 8K blocks instead of per-char decode calls.
     * Leftover chars past a newline stay buffered for the next call on
     * the same connection. Cap/EOF semantics match the original
     * char-by-char reader exactly.
     */
    static final class LineReader {
        private final BufferedReader in;
        private final char[] buffer = new char[8192];
        private int pos;
        private int length;

        LineReader(BufferedReader in) {
            this.in = in;
        }

        String readLineCapped(int maxChars) throws IOException {
            StringBuilder line = new StringBuilder(Math.min(maxChars, 8192));
            boolean overflow = false;
            boolean atEof = false;
            while (!atEof) {
                if (pos >= length) {
                    length = in.read(buffer, 0, buffer.length);
                    pos = 0;
                    if (length < 0) {
                        atEof = true;
                        break;
                    }
                }
                while (pos < length) {
                    char c = buffer[pos++];
                    if (c == '\n') {
                        if (overflow) {
                            throw new IOException("Centralized request line exceeds "
                                    + maxChars + " characters");
                        }
                        return line.toString();
                    }
                    if (c == '\r') {
                        continue;
                    }
                    if (line.length() < maxChars) {
                        line.append(c);
                    } else {
                        overflow = true;
                    }
                }
            }
            if (line.isEmpty() && !overflow) {
                return null;
            }
            if (overflow) {
                throw new IOException("Centralized request line exceeds " + maxChars + " characters");
            }
            return line.toString();
        }
    }

    private void handle(Socket client) {
        try (client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {
            // B2 handshake: the first message on every connection must be
            // a v1 hello carrying the token hash (when a token is set).
            LineReader lines = new LineReader(in);
            String first;
            try {
                first = lines.readLineCapped(MAX_LINE_CHARS);
            } catch (IOException tooLarge) {
                out.write(mapper.writeValueAsString(errorResponse(tooLarge.getMessage())));
                out.newLine();
                out.flush();
                return;
            }
            if (first == null) {
                return;
            }
            try {
                JsonNode hello = mapper.readTree(first);
                boolean versionOk = hello.path("v").asInt(0) == 1;
                boolean authorized = versionOk
                        && "hello".equals(hello.path("op").asText(""))
                        && (expectedTokenHash == null || java.security.MessageDigest.isEqual(
                                expectedTokenHash.getBytes(StandardCharsets.UTF_8),
                                hello.path("tokenHash").asText("").getBytes(StandardCharsets.UTF_8)));
                if (!authorized) {
                    out.write(mapper.writeValueAsString(errorResponse(versionOk
                            ? "unauthorized: valid hello with token required"
                            : "unsupported protocol version (expected v=1)")));
                    out.newLine();
                    out.flush();
                    return;
                }
                Logs.log("Centralized client connected: " + hello.path("nodeId").asText("(unknown)"));
                out.write(mapper.writeValueAsString(ok(electionBody())));
                out.newLine();
                out.flush();
            } catch (IOException parseFailure) {
                out.write(mapper.writeValueAsString(errorResponse(parseFailure.getMessage())));
                out.newLine();
                out.flush();
                return;
            }
            String line;
            while (true) {
                try {
                    line = lines.readLineCapped(MAX_LINE_CHARS);
                } catch (IOException tooLarge) {
                    out.write(mapper.writeValueAsString(errorResponse(tooLarge.getMessage())));
                    out.newLine();
                    out.flush();
                    break;
                }
                if (line == null) {
                    break;
                }
                JsonNode response;
                try {
                    response = dispatch(mapper.readTree(line));
                } catch (Exception failure) {
                    response = errorResponse(String.valueOf(failure.getMessage()));
                }
                out.write(mapper.writeValueAsString(response));
                out.newLine();
                out.flush();
            }
        } catch (IOException ignored) {
            // Client disconnected; per-connection state ends here.
        } finally {
            clients.remove(client);
        }
    }

    private JsonNode dispatch(JsonNode request) throws IOException {
        if (request.path("v").asInt(0) != 1) {
            return errorResponse("unsupported protocol version (expected v=1)");
        }
        // No store-wide monitor here: Storage operations synchronize
        // internally per call, and holding this store's monitor across a
        // dispatch would make attached shared-owner clients block behind
        // the owner's whole JGit sync cycle (which holds the same monitor
        // on this store) for network-length durations.
        {
            String op = request.path("op").asText("");
            // Standby listeners (failover quorum, G5b) answer election
            // probes but never serve records.
            if (!"leader".equals(electionRole)
                    && !op.equals("hello") && !op.equals("ping") && !op.equals("election")) {
                return errorResponse("not leader: standby does not serve records (role="
                        + electionRole + ")");
            }
            return switch (op) {
                case "hello", "ping", "election" -> ok(electionBody());
                case "readList" -> {
                    String file = request.path("file").asText();
                    ArrayNode body = mapper.createArrayNode();
                    String stamp;
                    // Stamp captured under the write lock with the content,
                    // so body and stamp can never straddle a concurrent write.
                    synchronized (writeLock) {
                        store.readList(file, JsonNode.class).forEach(body::add);
                        stamp = store.recordStamp(file);
                    }
                    ObjectNode response = ok(body);
                    if (stamp != null) {
                        response.put("stamp", stamp);
                    }
                    yield response;
                }
                case "writeList" -> {
                    // Regression (audit): a non-array body must never
                    // truncate the record file to an empty list.
                    JsonNode body = request.get("body");
                    if (body == null || !body.isArray()) {
                        yield errorResponse("writeList body must be a JSON array");
                    }
                    String file = request.path("file").asText();
                    List<JsonNode> nodes = new ArrayList<>();
                    body.forEach(nodes::add);
                    JsonNode baseStamp = request.get("baseStamp");
                    ObjectNode response;
                    // Conditional and unconditional writes both take the
                    // delegate write lock, so the stamp check+write is
                    // atomic against intervening dispatches.
                    synchronized (writeLock) {
                        if (baseStamp != null && !baseStamp.isNull()) {
                            String current = store.recordStamp(file);
                            if (current != null && !baseStamp.asText().equals(current)) {
                                yield errorResponse("Concurrent modification of " + file
                                        + ": another instance changed it since it was read. Re-read and retry.");
                            }
                        }
                        store.writeList(file, nodes);
                        response = ok(null);
                        String stamp = store.recordStamp(file);
                        if (stamp != null) {
                            response.put("stamp", stamp);
                        }
                    }
                    yield response;
                }
                case "appendEvent" -> {
                    JsonNode body = request.get("body");
                    if (body == null || !body.isObject()) {
                        yield errorResponse("appendEvent body must be a JSON object");
                    }
                    store.appendEvent(stringMap(body));
                    yield ok(null);
                }
                case "appendEvents" -> {
                    JsonNode body = request.get("body");
                    if (body == null || !body.isArray()) {
                        yield errorResponse("appendEvents body must be a JSON array");
                    }
                    java.util.List<Map<String, String>> events = new ArrayList<>();
                    for (JsonNode event : body) {
                        if (event == null || !event.isObject()) {
                            yield errorResponse("appendEvents entries must be JSON objects");
                        }
                        events.add(stringMap(event));
                    }
                    // Single batch call: Storage synchronizes the whole batch,
                    // preserving the atomicity the old dispatch monitor gave.
                    store.appendEvents(events);
                    yield ok(null);
                }
                case "recordStamp" -> {
                    ObjectNode response = ok(null);
                    String stamp = store.recordStamp(request.path("file").asText());
                    if (stamp != null) {
                        response.put("stamp", stamp);
                    }
                    yield response;
                }
                case "auditTail" -> {
                    // Offset-based audit replication (G5c): windowed read of
                    // complete lines after the caller's offset. Lines are
                    // {t: text, e: endOffset} so callers can advance past
                    // exactly the lines they applied. fileId (hash of the
                    // first line) lets a follower resuming from a NEW leader
                    // whose file extends the same prefix keep its offset
                    // instead of replaying the whole file.
                    long offset = Math.max(0, request.path("offset").asLong(0));
                    String requestedFileId = request.path("fileId").asText(null);
                    // Legacy followers (pre-G5c) send no fileId field and
                    // expect plain string lines; new clients always send it.
                    boolean legacyShape = !request.has("fileId");
                    Path auditPath = store.resolvePath("events", com.locaris.modules.Storage.AUDIT);
                    ObjectNode body = mapper.createObjectNode();
                    ArrayNode lines = mapper.createArrayNode();
                    String fileId = "empty";
                    long total = 0;
                    long next = 0;
                    if (java.nio.file.Files.isRegularFile(auditPath)) {
                        try (java.io.RandomAccessFile raf =
                                     new java.io.RandomAccessFile(auditPath.toFile(), "r")) {
                            total = raf.length();
                            long start = offset;
                            if (total == 0) {
                                fileId = "empty";
                                next = 0;
                            } else {
                                byte[] head = new byte[(int) Math.min(8192, total)];
                                raf.seek(0);
                                int headRead = raf.read(head);
                                int nl = -1;
                                for (int i = 0; i < headRead; i++) {
                                    if (head[i] == '\n') {
                                        nl = i;
                                        break;
                                    }
                                }
                                String firstLine = new String(head, 0,
                                        nl >= 0 ? nl : headRead, java.nio.charset.StandardCharsets.UTF_8);
                                if (firstLine.endsWith("\r")) {
                                    firstLine = firstLine.substring(0, firstLine.length() - 1);
                                }
                                fileId = RemoteRecordStore.sha256Hex(firstLine);
                                if (requestedFileId == null || !requestedFileId.equals(fileId)
                                        || start > total) {
                                    start = 0;
                                }
                            }
                            long windowEnd = Math.min(total, start + 4L * 1024 * 1024);
                            int windowLength = (int) (windowEnd - start);
                            if (windowLength > 0) {
                                byte[] window = new byte[windowLength];
                                raf.seek(start);
                                raf.readFully(window);
                                int lastNewline = -1;
                                for (int i = windowLength - 1; i >= 0; i--) {
                                    if (window[i] == '\n') {
                                        lastNewline = i;
                                        break;
                                    }
                                }
                                // Unterminated tail at EOF (torn/concurrent
                                // append): return nothing and do not advance —
                                // the completed line arrives in a later poll
                                // (or the leader truncates the fragment and
                                // rewrites it whole). A >4MB single line WITH
                                // more data beyond the window is returned
                                // whole-chunk (parse will skip it downstream)
                                // rather than wedging forever.
                                boolean unterminatedTailAtEof =
                                        lastNewline < 0 && windowEnd == total;
                                long segmentEnd = lastNewline >= 0
                                        ? start + lastNewline
                                        : (unterminatedTailAtEof ? start : windowEnd);
                                long lineStart = start;
                                for (long i = start; i < segmentEnd; i++) {
                                    if (window[(int) (i - start)] == '\n') {
                                        long lineEnd = i;
                                        String text = new String(window,
                                                (int) (lineStart - start), (int) (lineEnd - lineStart),
                                                java.nio.charset.StandardCharsets.UTF_8);
                                        if (text.endsWith("\r")) {
                                            text = text.substring(0, text.length() - 1);
                                        }
                                        if (legacyShape) {
                                            lines.add(text);
                                        } else {
                                            ObjectNode entry = mapper.createObjectNode();
                                            entry.put("t", text);
                                            entry.put("e", lineEnd + 1);
                                            lines.add(entry);
                                        }
                                        lineStart = lineEnd + 1;
                                    }
                                }
                                if (lineStart < segmentEnd) {
                                    String text = new String(window,
                                            (int) (lineStart - start), (int) (segmentEnd - lineStart),
                                            java.nio.charset.StandardCharsets.UTF_8);
                                    if (text.endsWith("\r")) {
                                        text = text.substring(0, text.length() - 1);
                                    }
                                    if (legacyShape) {
                                        lines.add(text);
                                    } else {
                                        ObjectNode entry = mapper.createObjectNode();
                                        entry.put("t", text);
                                        entry.put("e", segmentEnd);
                                        lines.add(entry);
                                    }
                                }
                                next = lastNewline >= 0 ? segmentEnd + 1
                                        : (unterminatedTailAtEof ? start : segmentEnd);
                            } else {
                                next = total == 0 ? 0 : start;
                            }
                        }
                    }
                    body.set("lines", lines);
                    body.put("fileId", fileId);
                    body.put("totalBytes", total);
                    body.put("nextOffset", next);
                    yield ok(body);
                }
                case "pathStamp" -> {
                    ObjectNode response = ok(null);
                    String stamp = store.pathStamp(resolve(request));
                    if (stamp != null) {
                        response.put("stamp", stamp);
                    }
                    yield response;
                }
                case "readJson" -> {
                    Path path = resolve(request);
                    ObjectNode response;
                    synchronized (writeLock) {
                        response = ok(store.readJson(path));
                        String stamp = store.pathStamp(path);
                        if (stamp != null) {
                            response.put("stamp", stamp);
                        }
                    }
                    yield response;
                }
                case "writeJson" -> {
                    Path path = resolve(request);
                    JsonNode baseStamp = request.get("baseStamp");
                    ObjectNode response;
                    synchronized (writeLock) {
                        if (baseStamp != null && !baseStamp.isNull()) {
                            String current = store.pathStamp(path);
                            if (current != null && !current.isEmpty()
                                    && !baseStamp.asText().equals(current)) {
                                yield errorResponse("Concurrent modification of " + path
                                        + ": another instance changed it since it was read. Re-read and retry.");
                            }
                        }
                        store.writeJson(path, request.get("body"));
                        response = ok(null);
                        String stamp = store.pathStamp(path);
                        if (stamp != null) {
                            response.put("stamp", stamp);
                        }
                    }
                    yield response;
                }
                default -> errorResponse("Unknown centralized op: " + op);
            };
        }
    }

    private Path resolve(JsonNode request) {
        String dir = request.path("dir").asText("");
        String name = request.path("name").asText("");
        return store.resolvePath(dir, name);
    }

    private static Map<String, String> stringMap(JsonNode body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body != null && body.isObject()) {
            body.properties().forEach(field -> map.put(
                    field.getKey(), field.getValue() == null ? "" : field.getValue().asText("")));
        }
        return map;
    }

    private ObjectNode ok(JsonNode body) {
        ObjectNode response = mapper.createObjectNode();
        response.put("v", 1);
        response.put("ok", true);
        if (body == null) {
            response.putNull("body");
        } else {
            response.set("body", body);
        }
        return response;
    }

    private ObjectNode errorResponse(String message) {
        ObjectNode response = mapper.createObjectNode();
        response.put("v", 1);
        response.put("ok", false);
        // Auditor minor: never echo unbounded/offending input back; parser
        // exception messages can embed the offending token verbatim.
        String safe = message == null ? "error" : message;
        response.put("error", safe.length() > 240 ? safe.substring(0, 240) + "…" : safe);
        return response;
    }

    @Override
    public void close() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
        }
        // Close live client sockets so handler threads blocked in
        // readLine actually exit instead of dispatching after close.
        for (Socket client : clients) {
            try {
                client.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
        }
        clients.clear();
        if (connections != null) {
            connections.shutdownNow();
        }
        if (instanceLock != null) {
            try {
                instanceLock.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
            instanceLock = null;
        }
    }
}
