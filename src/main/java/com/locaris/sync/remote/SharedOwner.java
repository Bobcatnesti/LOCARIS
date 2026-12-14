package com.locaris.sync.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.storage.ModeStores;
import com.locaris.storage.RecordStore;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Shared local owner for concurrent instances on one data directory:
 * the first starter (lock holder) serves its store over a loopback
 * {@link CentralServer} on an ephemeral port and publishes
 * {@code owner.json} (+ a persistent {@code config/owner-token.txt});
 * later starters attach as clients through a {@link RemoteRecordStore}
 * whose endpoint supplier re-reads {@code owner.json} on every
 * reconnect, so restarting the owner (new port) is picked up live.
 * All record writes stay serialized on the owner's single store —
 * this replaces the former hard single-instance refusal.
 */
public final class SharedOwner {
    static final String ENDPOINT_FILE = "owner.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long AWAIT_TIMEOUT_MS = 15_000;

    private SharedOwner() {
    }

    /** Starts the loopback owner server over {@code store} and publishes the endpoint. */
    public static CentralServer startOwner(RecordStore store, Path dataDirectory) throws IOException {
        String token = loadOrCreateToken(dataDirectory);
        CentralServer server = new CentralServer(store, null, InetAddress.getLoopbackAddress(), 0,
                token, null, true, false);
        try {
            server.start();
            writeEndpoint(dataDirectory, server.port());
        } catch (IOException | RuntimeException failure) {
            try {
                server.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
        Logs.log("Shared owner serving loopback 127.0.0.1:" + server.port()
                + " for data directory " + dataDirectory);
        return server;
    }

    /** Composition for an attached instance: remote store to the current owner, no local storage. */
    public static ModeStores.Composed clientComposed(Config config) throws IOException {
        Path dataDirectory = config.dataDirectory();
        awaitEndpoint(dataDirectory);
        String token = readToken(dataDirectory)
                .orElseThrow(() -> new IOException("Shared owner token missing for " + dataDirectory));
        RemoteRecordStore store = new RemoteRecordStore(endpointSupplier(dataDirectory),
                config.nodeId, 30_000, token, null, config.mode + " (shared)");
        return new ModeStores.Composed(store, null, store, store);
    }

    /** Closes both lifecycles (first failure wins, second still runs). */
    public static AutoCloseable composite(AutoCloseable first, AutoCloseable second) {
        return () -> {
            Exception failure = null;
            if (first != null) {
                try {
                    first.close();
                } catch (Exception e) {
                    failure = e;
                }
            }
            if (second != null) {
                try {
                    second.close();
                } catch (Exception e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        };
    }

    static Path tokenFile(Path dataDirectory) {
        return dataDirectory.resolve("config").resolve("owner-token.txt");
    }

    static String loadOrCreateToken(Path dataDirectory) throws IOException {
        Optional<String> existing = readToken(dataDirectory);
        if (existing.isPresent()) {
            return existing.get();
        }
        Path file = tokenFile(dataDirectory);
        Files.createDirectories(file.getParent());
        String token = UUID.randomUUID().toString();
        // Owner-only writer (under the instance lock): CREATE_NEW normally,
        // but a blank leftover file (crash between create and write) is
        // regenerated instead of wedging every future owner.
        if (Files.isRegularFile(file)) {
            Files.writeString(file, token, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            return token;
        }
        try {
            Files.writeString(file, token, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return token;
        } catch (java.nio.file.FileAlreadyExistsException raced) {
            return readToken(dataDirectory)
                    .filter(present -> !present.isEmpty())
                    .orElseGet(() -> {
                        try {
                            Files.writeString(file, token, StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                            return token;
                        } catch (IOException rewrite) {
                            throw new IllegalStateException("Shared owner token unreadable: " + file, rewrite);
                        }
                    });
        }
    }

    static Optional<String> readToken(Path dataDirectory) {
        try {
            Path file = tokenFile(dataDirectory);
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            String token = Files.readString(file).trim();
            return token.isEmpty() ? Optional.empty() : Optional.of(token);
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    static void writeEndpoint(Path dataDirectory, int port) throws IOException {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("port", port);
        node.put("updatedAt", Instant.now().toString());
        Path target = dataDirectory.resolve(ENDPOINT_FILE);
        Path temp = dataDirectory.resolve(ENDPOINT_FILE + ".tmp-" + UUID.randomUUID());
        Files.writeString(temp, MAPPER.writeValueAsString(node));
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static OptionalInt readEndpointPort(Path dataDirectory) {
        try {
            Path file = dataDirectory.resolve(ENDPOINT_FILE);
            if (!Files.isRegularFile(file)) {
                return OptionalInt.empty();
            }
            int port = MAPPER.readTree(Files.readString(file)).path("port").asInt(0);
            return port > 0 ? OptionalInt.of(port) : OptionalInt.empty();
        } catch (IOException | RuntimeException unreadable) {
            return OptionalInt.empty();
        }
    }

    static Supplier<List<InetSocketAddress>> endpointSupplier(Path dataDirectory) {
        return () -> {
            OptionalInt port = readEndpointPort(dataDirectory);
            return port.isPresent()
                    ? List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), port.getAsInt()))
                    : List.of();
        };
    }

    /** Waits until the owner endpoint is published, learnable token present, and TCP-connectable. */
    static void awaitEndpoint(Path dataDirectory) throws IOException {
        long deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            OptionalInt port = readEndpointPort(dataDirectory);
            if (port.isPresent() && readToken(dataDirectory).isPresent()) {
                try (Socket probe = new Socket()) {
                    probe.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port.getAsInt()), 500);
                    return;
                } catch (IOException notYet) {
                    // Owner still starting (or stale endpoint from a dead owner): keep waiting.
                }
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for the shared LOCARIS owner at " + dataDirectory);
            }
        }
        throw new IOException("Timed out waiting for the LOCARIS owner instance serving "
                + dataDirectory + " to become ready (owner.json/port/token). "
                + "If no owner is running, delete owner.json and start LOCARIS again.");
    }
}
