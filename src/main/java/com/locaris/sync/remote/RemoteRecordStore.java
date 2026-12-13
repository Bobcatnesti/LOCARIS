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
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Centralized client store (Phase 7): every {@link RecordStore} operation
 * is one newline-delimited JSON request to the master ({@link CentralServer}),
 * which applies it to its authoritative local Storage. The client keeps
 * no record cache, so two clients always see each other's writes.
 * Master election/failover are not implemented (see plan Phase 7 gate).
 */
public final class RemoteRecordStore implements RecordStore, SyncStatusProvider, AutoCloseable {
    private final String host;
    private final int port;
    private final String nodeId;
    private final ObjectMapper mapper;
    private final Object lock = new Object();
    private final Socket socket;
    private final BufferedReader in;
    private final BufferedWriter out;
    private volatile String lastResult = "not connected";
    private volatile Instant lastSyncAt;
    private volatile String lastError = "";

    public RemoteRecordStore(String host, int port, String nodeId) throws IOException {
        this(host, port, nodeId, 30_000);
    }

    RemoteRecordStore(String host, int port, String nodeId, int readTimeoutMillis) throws IOException {
        this.host = host;
        this.port = port;
        this.nodeId = nodeId;
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        Socket connected = new Socket(host, port);
        try {
            connected.setTcpNoDelay(true);
            // Bounded reads: a silent master must fail in bounded time
            // instead of wedging the UI thread forever (audit C4; full
            // reconnect remains FOLLOWUP B1).
            connected.setSoTimeout(readTimeoutMillis);
            this.in = new BufferedReader(new InputStreamReader(
                    connected.getInputStream(), StandardCharsets.UTF_8));
            this.out = new BufferedWriter(new OutputStreamWriter(
                    connected.getOutputStream(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException failure) {
            try {
                connected.close();
            } catch (IOException ignored) {
                // Construction already failed; close is best-effort.
            }
            throw failure;
        }
        this.socket = connected;
        this.lastResult = "connected";
        this.lastSyncAt = Instant.now();
    }

    private JsonNode request(ObjectNode request) throws IOException {
        synchronized (lock) {
            if (socket.isClosed()) {
                throw new IOException("Centralized connection to " + host + ":" + port + " is closed.");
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
    }

    private ObjectNode baseRequest(String op) {
        ObjectNode request = mapper.createObjectNode();
        request.put("op", op);
        return request;
    }

    @Override
    public <T> List<T> readList(String filename, Class<T> type) throws IOException {
        ObjectNode request = baseRequest("readList");
        request.put("file", filename);
        JsonNode body = request(request).get("body");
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
        request(request);
    }

    @Override
    public void appendEvent(Map<String, String> event) throws IOException {
        ObjectNode request = baseRequest("appendEvent");
        request.set("body", mapper.valueToTree(event));
        request(request);
    }

    @Override
    public void appendEvents(Collection<? extends Map<String, String>> events) throws IOException {
        ObjectNode request = baseRequest("appendEvents");
        request.set("body", mapper.valueToTree(events));
        request(request);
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
        ObjectNode request = baseRequest("readJson");
        request.put("dir", directoryOf(path));
        request.put("name", path.getFileName().toString());
        JsonNode body = request(request).get("body");
        if (body == null || body.isNull()) {
            throw new IOException("Centralized readJson returned no document for " + path);
        }
        return body;
    }

    @Override
    public void writeJson(Path path, JsonNode data) throws IOException {
        ObjectNode request = baseRequest("writeJson");
        request.put("dir", directoryOf(path));
        request.put("name", path.getFileName().toString());
        request.set("body", data);
        request(request);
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
        return new SyncStatus("centralized", nodeId, true, host + ":" + port,
                lastResult, lastSyncAt, false, lastError, List.of());
    }

    /** Pings the master; a successful round trip refreshes the status snapshot. */
    @Override
    public void syncNow() throws IOException {
        request(baseRequest("ping"));
    }

    @Override
    public void close() throws IOException {
        // Close outside the request lock: a thread blocked in readLine
        // (holding the lock) is released by the socket close, whereas
        // synchronizing first could hang shutdown behind a silent master.
        socket.close();
    }
}
