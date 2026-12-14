package com.locaris.sync.remote;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.locaris.storage.RecordStore;
import com.locaris.sync.SyncStatus;
import com.locaris.sync.SyncStatusProvider;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Centralized client store (Phase 7): every {@link RecordStore} operation
 * is one newline-delimited JSON request to the master ({@link CentralServer}),
 * which applies it to its authoritative local Storage. The client keeps
 * no record cache, so two clients always see each other's writes.
 * Automatic failover: (re)connects walk the candidate endpoints in order
 * and refuse a leader whose election epoch is older than one already
 * seen (a partitioned ex-master must not accept writes from a client
 * that has since failed over).
 */
public final class RemoteRecordStore implements RecordStore, SyncStatusProvider, AutoCloseable {
    private final String modeLabel;
    private final Supplier<List<InetSocketAddress>> candidates;
    private volatile InetSocketAddress connectedTo;
    private volatile long leaderEpoch = -1;
    private final String nodeId;
    private final String tokenHashHex;
    private final javax.net.ssl.SSLSocketFactory tlsFactory;
    private final ObjectMapper mapper;
    private final Object lock = new Object();
    private final int readTimeoutMillis;
    private volatile Socket socket;
    private BufferedReader in;
    private BufferedWriter out;
    /** Optimistic-concurrency stamps from this client's last content reads (G5a). */
    private final java.util.Map<String, String> trackedStamps = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, String> trackedPathStamps = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String lastResult = "not connected";
    private volatile Instant lastSyncAt;
    private volatile String lastError = "";

    public RemoteRecordStore(String host, int port, String nodeId) throws IOException {
        this(host, port, nodeId, 30_000, "", null);
    }

    RemoteRecordStore(String host, int port, String nodeId, int readTimeoutMillis) throws IOException {
        this(host, port, nodeId, readTimeoutMillis, "", null);
    }

    RemoteRecordStore(String host, int port, String nodeId, int readTimeoutMillis, String masterToken)
            throws IOException {
        this(host, port, nodeId, readTimeoutMillis, masterToken, null);
    }

    /** Ordered failover candidates: each (re)connect tries them in preference order. */
    public RemoteRecordStore(List<InetSocketAddress> candidates, String nodeId) throws IOException {
        this(() -> candidates, nodeId, 30_000, "", null);
    }

    /** Ordered failover candidates with token/TLS (failover wiring). */
    public RemoteRecordStore(List<InetSocketAddress> candidates, String nodeId, int readTimeoutMillis,
                             String masterToken, javax.net.ssl.SSLSocketFactory tlsFactory) throws IOException {
        this(() -> candidates, nodeId, readTimeoutMillis, masterToken, tlsFactory);
    }

    RemoteRecordStore(String host, int port, String nodeId, int readTimeoutMillis, String masterToken,
                      javax.net.ssl.SSLSocketFactory tlsFactory) throws IOException {
        this(() -> List.of(new InetSocketAddress(host, port)), nodeId, readTimeoutMillis, masterToken, tlsFactory);
    }

    /**
     * Supplier-backed candidates, re-read on every (re)connect so an
     * endpoint that moves (local shared-owner file, G2) is picked up
     * without restarting the client.
     */
    RemoteRecordStore(Supplier<List<InetSocketAddress>> candidates, String nodeId, int readTimeoutMillis,
                      String masterToken, javax.net.ssl.SSLSocketFactory tlsFactory) throws IOException {
        this(candidates, nodeId, readTimeoutMillis, masterToken, tlsFactory, "centralized");
    }

    RemoteRecordStore(Supplier<List<InetSocketAddress>> candidates, String nodeId, int readTimeoutMillis,
                      String masterToken, javax.net.ssl.SSLSocketFactory tlsFactory,
                      String modeLabel) throws IOException {
        this.modeLabel = modeLabel;
        this.candidates = candidates;
        this.nodeId = nodeId;
        this.tokenHashHex = sha256Hex(masterToken == null ? "" : masterToken);
        this.tlsFactory = tlsFactory;
        this.readTimeoutMillis = readTimeoutMillis;
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        connectLocked();
        this.lastResult = "connected";
        this.lastSyncAt = Instant.now();
    }

    /** Builds a client TLS factory from a JKS/PKCS12 truststore (B3). */
    static javax.net.ssl.SSLSocketFactory clientTlsFactory(Path truststore, String password)
            throws IOException {
        try {
            java.security.KeyStore ts = java.security.KeyStore.getInstance(
                    java.security.KeyStore.getDefaultType());
            try (var in = java.nio.file.Files.newInputStream(truststore)) {
                ts.load(in, password.toCharArray());
            }
            var tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                    javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ts);
            var context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(null, tmf.getTrustManagers(), null);
            return context.getSocketFactory();
        } catch (Exception failure) {
            if (failure instanceof IOException io) {
                throw io;
            }
            throw new IOException("Failed to build TLS client factory from " + truststore
                    + ": " + failure.getMessage(), failure);
        }
    }

    /**
     * (Re)establishes the socket and streams, walking the candidate
     * endpoints in order (failover). Caller holds {@link #lock} or is constructing.
     */
    private void connectLocked() throws IOException {
        List<InetSocketAddress> options = candidates.get();
        if (options == null || options.isEmpty()) {
            connectedTo = null;
            throw new IOException("No centralized master candidates configured.");
        }
        IOException lastFailure = null;
        for (InetSocketAddress candidate : options) {
            try {
                connectOneLocked(candidate);
                return;
            } catch (IOException failure) {
                lastFailure = failure;
            }
        }
        connectedTo = null;
        throw lastFailure;
    }

    private void connectOneLocked(InetSocketAddress candidate) throws IOException {
        Socket connected = tlsFactory != null ? tlsFactory.createSocket() : new Socket();
        try {
            connected.connect(candidate, readTimeoutMillis);
            if (connected instanceof javax.net.ssl.SSLSocket ssl) {
                ssl.startHandshake();
            }
            connected.setTcpNoDelay(true);
            // Bounded reads: a silent master must fail in bounded time
            // instead of wedging the UI thread forever (audit C4).
            connected.setSoTimeout(readTimeoutMillis);
            BufferedReader newIn = new BufferedReader(new InputStreamReader(
                    connected.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter newOut = new BufferedWriter(new OutputStreamWriter(
                    connected.getOutputStream(), StandardCharsets.UTF_8));
            // Validate hello + fencing on the candidate streams BEFORE
            // swapping them in, so a refused candidate cannot poison the
            // connection fields the retryable-request path relies on.
            JsonNode helloBody = helloLocked(newOut, newIn);
            String role = helloBody == null || helloBody.isNull()
                    ? "leader" : helloBody.path("role").asText("leader");
            long epoch = helloBody == null || helloBody.isNull()
                    ? 0 : helloBody.path("epoch").asLong(0);
            if (!"leader".equals(role)) {
                throw new IOException("Centralized peer at " + endpoint(candidate)
                        + " is not serving as leader (role=" + role + ").");
            }
            if (epoch < leaderEpoch) {
                throw new IOException("Stale centralized leader at " + endpoint(candidate)
                        + " (epoch " + epoch + " < current " + leaderEpoch + "); refusing it.");
            }
            leaderEpoch = Math.max(leaderEpoch, epoch);
            Socket previous = this.socket;
            this.socket = connected;
            this.in = newIn;
            this.out = newOut;
            connectedTo = candidate;
            if (previous != null) {
                try {
                    previous.close();
                } catch (IOException ignored) {
                    // Replaced socket; close is best-effort.
                }
            }
        } catch (IOException | RuntimeException failure) {
            try {
                connected.close();
            } catch (IOException ignored) {
                // Construction/reconnect already failed; close is best-effort.
            }
            throw failure;
        }
    }

    /** Authentication handshake (B2): first message on every connection. Returns the hello body (role/epoch, may be null on old masters). */
    private JsonNode helloLocked(BufferedWriter helloOut, BufferedReader helloIn) throws IOException {
        ObjectNode hello = baseRequest("hello");
        hello.put("nodeId", nodeId);
        hello.put("tokenHash", tokenHashHex);
        helloOut.write(mapper.writeValueAsString(hello));
        helloOut.newLine();
        helloOut.flush();
        String line = helloIn.readLine();
        if (line == null) {
            throw new IOException("Centralized master closed the connection during handshake.");
        }
        JsonNode response = mapper.readTree(line);
        if (!response.path("ok").asBoolean(false)) {
            throw new IOException("Centralized master rejected connection: "
                    + response.path("error").asText("unauthorized"));
        }
        return response.get("body");
    }

    /** Epoch of the leader this store last helloed with (-1 before any connect). */
    public long leaderEpoch() {
        return leaderEpoch;
    }

    /** Election state of the connected master ({@code role}/{@code epoch} body); used by failover probing. */
    public JsonNode election() throws IOException {
        return request(baseRequest("election")).get("body");
    }

    /** Audit replication tail (G5c): complete audit lines after {@code offset} for the leader file identified by {@code fileId}. */
    public JsonNode readAuditTail(long offset, String fileId) throws IOException {
        ObjectNode request = baseRequest("auditTail");
        request.put("offset", offset);
        // Always send the field (null when unknown): its presence selects
        // the {t,e} response shape; its absence is the legacy shape.
        if (fileId == null) {
            request.putNull("fileId");
        } else {
            request.put("fileId", fileId);
        }
        return request(request).get("body");
    }

    /** Endpoint currently connected to, or the first candidate (status display). */
    public String endpoint() {
        InetSocketAddress current = connectedTo;
        if (current != null) {
            return endpoint(current);
        }
        List<InetSocketAddress> options = candidates.get();
        return options == null || options.isEmpty() ? "(none)" : endpoint(options.get(0));
    }

    private static String endpoint(InetSocketAddress address) {
        return address.getHostString() + ":" + address.getPort();
    }

    static String sha256Hex(String token) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Ends the current connection and reconnects once (B1 recovery after master restart). */
    private void reconnectLocked() throws IOException {
        // connectLocked closes the previous socket after the new one is
        // established; on failure the old (broken) socket stays assigned
        // so later ops retry reconnect instead of dereferencing null.
        connectLocked();
        lastResult = "reconnected";
    }

    /**
     * Sends one request. Retryable (idempotent) operations reconnect
     * once and resend after a connection failure (B1: master restart);
     * non-idempotent appends never retry, so events cannot duplicate.
     */
    private JsonNode request(ObjectNode request, boolean retryable) throws IOException {
        synchronized (lock) {
            try {
                return requestLocked(request);
            } catch (IOException failure) {
                if (!retryable) {
                    throw failure;
                }
                reconnectLocked();
                return requestLocked(request);
            }
        }
    }

    private JsonNode requestLocked(ObjectNode request) throws IOException {
        Socket current = this.socket;
        if (current == null || current.isClosed()) {
            throw new IOException("Centralized connection to " + endpoint() + " is closed.");
        }
        try {
            out.write(mapper.writeValueAsString(request));
            out.newLine();
            out.flush();
            String line = in.readLine();
            if (line == null) {
                throw new IOException("Centralized master closed the connection.");
            }
            JsonNode response = mapper.readTree(line);
            if (!response.path("ok").asBoolean(false)) {
                throw new IOException("Centralized master error: "
                        + response.path("error").asText("unknown error"));
            }
            lastResult = "ok";
            lastSyncAt = Instant.now();
            lastError = "";
            return response;
        } catch (IOException failure) {
            lastResult = "error: " + failure.getMessage();
            lastError = String.valueOf(failure.getMessage());
            throw failure;
        }
    }

    private JsonNode request(ObjectNode request) throws IOException {
        return request(request, true);
    }

    private ObjectNode baseRequest(String op) {
        ObjectNode request = mapper.createObjectNode();
        request.put("v", 1);
        request.put("op", op);
        return request;
    }

    @Override
    public <T> List<T> readList(String filename, Class<T> type) throws IOException {
        ObjectNode request = baseRequest("readList");
        request.put("file", filename);
        JsonNode response = request(request);
        JsonNode body = response.get("body");
        JsonNode stamp = response.get("stamp");
        if (stamp != null && !stamp.isNull()) {
            trackedStamps.put(filename, stamp.asText());
        }
        List<T> result = new ArrayList<>();
        if (body == null || body.isNull()) {
            return result;
        }
        if (body.isArray()) {
            for (JsonNode element : body) {
                if (!element.isNull()) {
                    result.add(mapper.treeToValue(element, type));
                }
            }
            return result;
        }
        if (body.isObject()) {
            body.elements().forEachRemaining(element -> {
                if (!element.isNull()) {
                    try {
                        result.add(mapper.treeToValue(element, type));
                    } catch (IOException e) {
                        throw new IllegalStateException("Centralized readList conversion failed", e);
                    }
                }
            });
            return result;
        }
        throw new IOException("Centralized readList returned a non-array body for " + filename);
    }

    @Override
    public <T> void writeList(String filename, List<T> records) throws IOException {
        ObjectNode request = baseRequest("writeList");
        request.put("file", filename);
        request.set("body", mapper.valueToTree(records));
        String baseStamp = trackedStamps.get(filename);
        if (baseStamp != null) {
            request.put("baseStamp", baseStamp);
        }
        // Conditional writes are non-retryable (see writeJson): resending
        // the same baseStamp after a lost response would spuriously
        // conflict when the first attempt actually landed.
        JsonNode response = request(request, baseStamp == null);
        JsonNode stamp = response.get("stamp");
        if (stamp != null && !stamp.isNull()) {
            trackedStamps.put(filename, stamp.asText());
        }
    }

    @Override
    public void appendEvent(Map<String, String> event) throws IOException {
        ObjectNode request = baseRequest("appendEvent");
        request.set("body", mapper.valueToTree(event));
        // Non-idempotent: never auto-retry (would duplicate the event).
        request(request, false);
    }

    @Override
    public void appendEvents(Collection<? extends Map<String, String>> events) throws IOException {
        ObjectNode request = baseRequest("appendEvents");
        request.set("body", mapper.valueToTree(events));
        request(request, false);
    }

    @Override
    public String recordStamp(String filename) {
        try {
            ObjectNode request = baseRequest("recordStamp");
            request.put("file", filename);
            JsonNode stamp = request(request).get("stamp");
            return stamp == null || stamp.isNull() ? null : stamp.asText();
        } catch (IOException e) {
            // Stamp contract: null means "unknown, do not cache".
            return null;
        }
    }

    @Override
    public JsonNode readJson(Path path) throws IOException {
        // Refresh the tracked stamp BEFORE reading when we have one: if the
        // read then fails (corrupt content), a repair writeJson must be
        // allowed to overwrite the exact content just observed (mirrors
        // Storage.readObject's pre-parse tracking).
        if (trackedPathStamps.containsKey(pathKey(path))) {
            String current = pathStamp(path);
            if (current != null) {
                trackedPathStamps.put(pathKey(path), current);
            } else {
                // Stamp op failed: forget the stale stamp rather than let a
                // repair write be rejected against a stamp we could not refresh.
                trackedPathStamps.remove(pathKey(path));
            }
        }
        ObjectNode request = baseRequest("readJson");
        request.put("dir", directoryOf(path));
        request.put("name", path.getFileName().toString());
        JsonNode response = request(request);
        JsonNode body = response.get("body");
        if (body == null || body.isNull()) {
            throw new IOException("Centralized readJson returned no document for " + path);
        }
        JsonNode stamp = response.get("stamp");
        if (stamp != null && !stamp.isNull()) {
            trackedPathStamps.put(pathKey(path), stamp.asText());
        }
        return body;
    }

    @Override
    public void writeJson(Path path, JsonNode data) throws IOException {
        ObjectNode request = baseRequest("writeJson");
        request.put("dir", directoryOf(path));
        request.put("name", path.getFileName().toString());
        request.set("body", data);
        String baseStamp = trackedPathStamps.get(pathKey(path));
        if (baseStamp != null) {
            request.put("baseStamp", baseStamp);
        }
        // Conditional writes are non-retryable: resending the same
        // baseStamp after a lost response would spuriously conflict when
        // the first attempt actually landed.
        JsonNode response = request(request, baseStamp == null);
        JsonNode stamp = response.get("stamp");
        if (stamp != null && !stamp.isNull()) {
            trackedPathStamps.put(pathKey(path), stamp.asText());
        }
    }

    @Override
    public String pathStamp(Path path) {
        try {
            ObjectNode request = baseRequest("pathStamp");
            request.put("dir", directoryOf(path));
            request.put("name", path.getFileName().toString());
            JsonNode stamp = request(request).get("stamp");
            return stamp == null || stamp.isNull() ? null : stamp.asText();
        } catch (IOException e) {
            return null;
        }
    }

    private static String pathKey(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    private static String directoryOf(Path path) {
        Path parent = path.getParent();
        return parent == null ? "" : parent.toString();
    }

    @Override
    public Path resolvePath(String directory, String filename) {
        return Path.of(directory, filename);
    }

    @Override
    public ObjectMapper mapper() {
        return mapper.copy();
    }

    @Override
    public SyncStatus status() {
        return new SyncStatus(modeLabel, nodeId, true, endpoint(),
                lastResult, lastSyncAt, false, lastError, List.of());
    }

    /** Pings the master; a successful round trip refreshes the status snapshot. */
    @Override
    public void syncNow() throws IOException {
        request(baseRequest("ping"));
    }

    @Override
    public void close() throws IOException {
        connectedTo = null;
        // Close outside the request lock: a thread blocked in readLine
        // (holding the lock) is released by the socket close, whereas
        // synchronizing first could hang shutdown behind a silent master.
        Socket current = this.socket;
        if (current != null) {
            current.close();
        }
    }
}
