package com.locaris.sync.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;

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
import java.util.concurrent.Executors;

/**
 * Centralized master (Phase 7): serves {@link RemoteRecordStore} requests
 * against one authoritative local {@link Storage}. Newline-delimited JSON
 * wire protocol ({@code {op, file/dir/name, body}} →
 * {@code {ok, body/stamp | error}}). One daemon thread per client.
 * Election/failover are out of scope here — a stopped master stops the
 * system (clients fail loudly); that gate is documented in the plan.
 */
public final class CentralServer implements AutoCloseable {
    private final Storage storage;
    private final InetAddress bind;
    private final int requestedPort;
    private final ObjectMapper mapper = new ObjectMapper();
    private ServerSocket serverSocket;
    private ExecutorService connections;
    private Thread acceptThread;
    private volatile boolean running;

    public CentralServer(Storage storage, InetAddress bind, int port) {
        this.storage = storage;
        this.bind = bind;
        this.requestedPort = port;
    }

    /** Blocking master entry point used by {@code nodes.Centralized} in master role. */
    public static void start(Config config) throws IOException {
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();
        InetAddress bind = InetAddress.getByName(config.nodeIp);
        try (CentralServer server = new CentralServer(storage, bind, config.nodePort)) {
            server.start();
            Logs.log("Centralized master listening on " + config.nodeIp + ":" + server.port()
                    + " (data " + config.dataDirectory() + ")");
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket(requestedPort, 50, bind);
        running = true;
        connections = Executors.newCachedThreadPool(runnable -> {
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

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                connections.submit(() -> handle(client));
            } catch (IOException e) {
                if (running) {
                    Logs.error("Centralized accept failed", e);
                }
                return;
            }
        }
    }

    private void handle(Socket client) {
        try (client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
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
        }
    }

    private JsonNode dispatch(JsonNode request) throws IOException {
        synchronized (storage) {
            String op = request.path("op").asText("");
            return switch (op) {
                case "ping" -> ok(null);
                case "readList" -> {
                    String file = request.path("file").asText();
                    List<JsonNode> nodes = storage.readList(file, JsonNode.class);
                    ArrayNode body = mapper.createArrayNode();
                    nodes.forEach(body::add);
                    yield ok(body);
                }
                case "writeList" -> {
                    String file = request.path("file").asText();
                    List<JsonNode> nodes = new ArrayList<>();
                    JsonNode body = request.get("body");
                    if (body != null && body.isArray()) {
                        body.forEach(nodes::add);
                    }
                    storage.writeList(file, nodes);
                    yield ok(null);
                }
                case "appendEvent" -> {
                    storage.appendEvent(stringMap(request.get("body")));
                    yield ok(null);
                }
                case "appendEvents" -> {
                    JsonNode body = request.get("body");
                    if (body != null && body.isArray()) {
                        for (JsonNode event : body) {
                            storage.appendEvent(stringMap(event));
                        }
                    }
                    yield ok(null);
                }
                case "recordStamp" -> {
                    ObjectNode response = ok(null);
                    String stamp = storage.recordStamp(request.path("file").asText());
                    if (stamp != null) {
                        response.put("stamp", stamp);
                    }
                    yield response;
                }
                case "readJson" -> ok(storage.readJson(resolve(request)));
                case "writeJson" -> {
                    storage.writeJson(resolve(request), request.get("body"));
                    yield ok(null);
                }
                default -> errorResponse("Unknown centralized op: " + op);
            };
        }
    }

    private Path resolve(JsonNode request) {
        String dir = request.path("dir").asText("");
        String name = request.path("name").asText("");
        return storage.resolvePath(dir, name);
    }

    private static Map<String, String> stringMap(JsonNode body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body != null && body.isObject()) {
            body.fields().forEachRemaining(field -> map.put(
                    field.getKey(), field.getValue() == null ? "" : field.getValue().asText("")));
        }
        return map;
    }

    private ObjectNode ok(JsonNode body) {
        ObjectNode response = mapper.createObjectNode();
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
        response.put("ok", false);
        response.put("error", message);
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
        if (connections != null) {
            connections.shutdownNow();
        }
    }
}
