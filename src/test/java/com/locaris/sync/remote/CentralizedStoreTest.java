package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.nodes.Centralized;
import com.locaris.modules.LocarisApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7 loopback proof: a client RemoteRecordStore reads/writes the
 * master's authoritative Storage over a real socket; a second direct
 * reader of the master directory sees the same records.
 */
class CentralizedStoreTest {
    @TempDir
    Path root;

    private static Employee employee(String id, String username) {
        return new Employee(id, username, "Records Administrator", "Administrator", "H-" + id,
                "Records", "", true, "admin", Instant.EPOCH, "hash", "rehash", Instant.EPOCH, true);
    }

    @Test
    void clientAndMasterShareOneAuthoritativeStoreOverSocket() throws Exception {
        Path masterDir = root.resolve("master");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        RemoteRecordStore client = null;
        try {
            client = new RemoteRecordStore("127.0.0.1", server.port(), "client-1");
            client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));

            List<Employee> viaClient = client.readList(Storage.EMPLOYEES, Employee.class);
            assertEquals(List.of("admin"), viaClient.stream().map(Employee::username).toList());

            // The master-side direct reader sees the client's write.
            assertEquals(List.of("admin"), masterStorage
                    .readList(Storage.EMPLOYEES, Employee.class).stream()
                    .map(Employee::username).toList());

            // Config JSON round-trips through the wire (PolicyService path).
            var policiesPath = client.resolvePath("config", "policies.json");
            var node = client.mapper().createObjectNode();
            node.put("loanDays", 9);
            client.writeJson(policiesPath, node);
            assertEquals(9, client.readJson(policiesPath).get("loanDays").asInt());
            assertTrue(Files.readString(masterDir.resolve("config/policies.json")).contains("9"));

            // Audit events land in the master's audit stream.
            client.appendEvent(Map.of("action", "CENTRALIZED_TEST", "actor", "client-1",
                    "timestamp", Instant.now().toString()));
            assertTrue(masterStorage.readEvents().stream()
                    .anyMatch(event -> "CENTRALIZED_TEST".equals(event.path("action").asText())));

            // Batch appends land as one batch on the master.
            client.appendEvents(List.of(
                    Map.of("action", "BATCH_ONE", "actor", "client-1",
                            "timestamp", Instant.now().toString()),
                    Map.of("action", "BATCH_TWO", "actor", "client-1",
                            "timestamp", Instant.now().toString())));
            java.util.List<String> actions = masterStorage.readEvents().stream()
                    .map(event -> event.path("action").asText()).toList();
            int batchOne = actions.indexOf("BATCH_ONE");
            assertTrue(batchOne >= 0 && actions.get(batchOne + 1).equals("BATCH_TWO"),
                    "batch events must land consecutively: " + actions);

            // Optimistic concurrency (G5a): a second client writing over a
            // list this client read before the intervening write is refused
            // loudly instead of silently losing the intervening write.
            RemoteRecordStore other = new RemoteRecordStore("127.0.0.1", server.port(), "client-2");
            try {
                List<Employee> staleView = client.readList(Storage.EMPLOYEES, Employee.class);
                other.writeList(Storage.EMPLOYEES, List.of(
                        employee("e9", "intervening"), employee("e1", "admin")));
                RemoteRecordStore staleWriter = client;
                IOException conflict = assertThrows(IOException.class,
                        () -> staleWriter.writeList(Storage.EMPLOYEES, staleView));
                assertTrue(conflict.getMessage().contains("Concurrent modification"),
                        conflict.getMessage());
                // Re-read (fresh stamp) then write succeeds.
                List<Employee> fresh = client.readList(Storage.EMPLOYEES, Employee.class);
                client.writeList(Storage.EMPLOYEES, fresh);
            } finally {
                other.close();
            }

            // Stamp exists and changes after a differently-sized write.
            String stamp1 = client.recordStamp(Storage.EMPLOYEES);
            assertNotNull(stamp1);
            client.writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin"), employee("e2", "clerk.one")));
            String stamp2 = client.recordStamp(Storage.EMPLOYEES);
            assertNotNull(stamp2);
            assertTrue(!stamp1.equals(stamp2), "Record stamp should change after a write");

            // Sync status reflects the live connection; syncNow pings.
            client.syncNow();
            assertTrue(client.status().configured());
            assertTrue(client.status().remote().contains(":" + server.port()), client.status().remote());
            assertEquals("ok", client.status().lastResult());
        } finally {
            if (client != null) {
                client.close();
            }
            server.close();
        }
    }

    @Test
    void malformedWriteListDoesNotTruncateRecords() throws Exception {
        // Audit regression: a non-array writeList body previously returned
        // ok:true and truncated the record file to an empty list.
        Path masterDir = root.resolve("master3");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        try {
            String employees = Files.readString(masterDir.resolve("records/employees.json"));
            assertTrue(employees.contains("admin") || employees.isBlank() || employees.contains("]"),
                    "sanity: master employees file readable");
            try (var socket = new java.net.Socket("127.0.0.1", server.port());
                 var out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                         socket.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
                 var in = new java.io.BufferedReader(new java.io.InputStreamReader(
                         socket.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                out.write("{\"v\":1,\"op\":\"hello\",\"nodeId\":\"raw-test\",\"tokenHash\":\"\"}\n");
                out.flush();
                assertTrue(in.readLine().contains("\"ok\":true"));
                out.write("{\"v\":1,\"op\":\"writeList\",\"file\":\"employees.json\",\"body\":[{\"id\":\"e1\"}]}\n");
                out.flush();
                assertTrue(in.readLine().contains("\"ok\":true"));
                out.write("{\"v\":1,\"op\":\"writeList\",\"file\":\"employees.json\",\"body\":{\"x\":1}}\n");
                out.flush();
                String rejected = in.readLine();
                assertTrue(rejected.contains("\"ok\":false"), rejected);
                out.write("{\"v\":1,\"op\":\"readList\",\"file\":\"employees.json\"}\n");
                out.flush();
                assertTrue(in.readLine().contains("e1"),
                        "Malformed writeList must not truncate existing records");
            }
        } finally {
            server.close();
        }
    }

    @Test
    void centralizedClientBackendIsTheCentralizedNodeItself() throws Exception {
        Path masterDir = root.resolve("master2");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        try {
            Config config = new Config(Map.of(
                    "LOCARIS_MODE", "centralized",
                    "LOCARIS_CENTRALIZED_ROLE", "client",
                    "LOCARIS_MASTER_HOST", "127.0.0.1",
                    "LOCARIS_MASTER_PORT", String.valueOf(server.port()),
                    "LOCARIS_DATA_DIR", root.resolve("client2").toString())::get);
            try (LocarisApplication application = LocarisApplication.initialize(config)) {
                assertTrue(application.backend() instanceof Centralized,
                        "Centralized client's backend must be the Centralized node itself");
                assertEquals("centralized", application.backend().mode());
                assertNull(application.backend().localStorage());
                assertNotNull(application.backend().syncProvider());
                application.backend().syncProvider().syncNow();
                assertEquals("ok", application.backend().syncProvider().status().lastResult());
            }
        } finally {
            server.close();
        }
    }

    @Test
    void clientReconnectsAfterMasterRestart() throws Exception {
        Path masterDir = root.resolve("master-reconnect");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer first = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        first.start();
        int port = first.port();
        RemoteRecordStore client = new RemoteRecordStore("127.0.0.1", port, "reconnect-test");
        CentralServer second = null;
        try {
            client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
            first.close();

            second = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), port);
            second.start();
            // Same client, no restart: idempotent read reconnects and succeeds.
            assertEquals(List.of("admin"), client.readList(Storage.EMPLOYEES, Employee.class)
                    .stream().map(Employee::username).toList());
        } finally {
            client.close();
            if (second != null) {
                second.close();
            }
            first.close();
        }
    }

    @Test
    void unsupportedProtocolVersionIsRejected() throws Exception {
        Path masterDir = root.resolve("master-v");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        try (var socket = new java.net.Socket("127.0.0.1", server.port());
             var out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                     socket.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
             var in = new java.io.BufferedReader(new java.io.InputStreamReader(
                     socket.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            out.write("{\"v\":1,\"op\":\"hello\",\"nodeId\":\"raw-test\",\"tokenHash\":\"\"}\n");
            out.flush();
            assertTrue(in.readLine().contains("\"ok\":true"));
            out.write("{\"v\":2,\"op\":\"ping\"}\n");
            out.flush();
            String response = in.readLine();
            assertTrue(response.contains("\"ok\":false"), response);
            assertTrue(response.contains("unsupported protocol version"), response);
            out.write("{\"v\":1,\"op\":\"ping\"}\n");
            out.flush();
            assertTrue(in.readLine().contains("\"ok\":true"));
        } finally {
            server.close();
        }
    }

    @Test
    void silentMasterTimesOutAndCloseDoesNotHang() throws Exception {
        // Audit C4 regression: an accept-and-never-reply master must fail
        // reads in bounded time, and close() must not block behind them.
        try (var stub = new java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                try {
                    stub.accept();
                    Thread.sleep(30_000);
                } catch (Exception ignored) {
                    // Stub teardown.
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            long started = System.nanoTime();
            // The hello handshake is part of connect, so construction
            // itself times out promptly against a silent master.
            assertThrows(java.io.IOException.class, () -> new RemoteRecordStore(
                    "127.0.0.1", stub.getLocalPort(), "silent-test", 500));
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            assertTrue(elapsedMillis < 10_000,
                    "Silent master must time out promptly, took " + elapsedMillis + "ms");
        }
    }

    @Test
    void requestLineCapRejectsOversizedLines() throws Exception {
        assertEquals("ab", CentralServer.readLineCapped(
                new java.io.BufferedReader(new java.io.StringReader("ab\nnext")), 3));
        assertThrows(java.io.IOException.class, () -> CentralServer.readLineCapped(
                new java.io.BufferedReader(new java.io.StringReader("abcd\n")), 3));
    }

    @Test
    void secondMasterOnSameDataDirIsRejectedAndCloseDropsClients() throws Exception {
        Path masterDir = root.resolve("master-lock");
        Storage first = new Storage(masterDir);
        first.initialize();
        CentralServer server1 = new CentralServer(first, InetAddress.getLoopbackAddress(), 0);
        server1.start();
        CentralServer server2 = null;
        RemoteRecordStore client = null;
        try {
            server2 = new CentralServer(new Storage(masterDir), InetAddress.getLoopbackAddress(), 0);
            CentralServer secondRef = server2;
            assertThrows(java.io.IOException.class, secondRef::start,
                    "A second master on the same data directory must fail (instance lock)");

            client = new RemoteRecordStore("127.0.0.1", server1.port(), "close-test");
            client.syncNow();
            server1.close();
            RemoteRecordStore closedClient = client;
            assertThrows(java.io.IOException.class, closedClient::syncNow,
                    "Closing the server must drop connected clients");
        } finally {
            if (client != null) {
                client.close();
            }
            if (server2 != null) {
                server2.close();
            }
            server1.close();
        }
    }

    @Test
    void tokenAuthRejectsWrongTokenAndAcceptsRightToken() throws Exception {
        Path masterDir = root.resolve("master-auth");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage,
                InetAddress.getLoopbackAddress(), 0, "s3cret-token");
        server.start();
        try {
            assertThrows(java.io.IOException.class, () -> new RemoteRecordStore(
                    "127.0.0.1", server.port(), "bad-client", 5_000, "wrong-token"));
            assertThrows(java.io.IOException.class, () -> new RemoteRecordStore(
                    "127.0.0.1", server.port(), "no-token-client", 5_000, ""));
            try (RemoteRecordStore client = new RemoteRecordStore(
                    "127.0.0.1", server.port(), "good-client", 5_000, "s3cret-token")) {
                client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
                assertEquals(List.of("admin"), client.readList(Storage.EMPLOYEES, Employee.class)
                        .stream().map(Employee::username).toList());
            }
        } finally {
            server.close();
        }
    }

    @Test
    void tlsMasterServesTlsClientsAndRefusesPlaintextNonLoopback() throws Exception {
        // Non-loopback plaintext refusal (token set, TLS off, no ack).
        Storage refusedStorage = new Storage(root.resolve("master-tls-refused"));
        refusedStorage.initialize();
        CentralServer refused = new CentralServer(refusedStorage,
                InetAddress.getByName("0.0.0.0"), 0, "tok", null, false);
        java.io.IOException refusal = assertThrows(java.io.IOException.class, refused::start);
        assertTrue(refusal.getMessage().contains("TLS"), refusal.getMessage());
        refused.close();

        Path keystore = root.resolve("tls/keystore.jks");
        Files.createDirectories(keystore.getParent());
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process generation = new ProcessBuilder(keytool, "-genkeypair", "-alias", "locaris",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365", "-dname", "CN=localhost",
                "-keystore", keystore.toString(), "-storetype", "JKS",
                "-storepass", "testpass", "-keypass", "testpass")
                .redirectErrorStream(true).start();
        String keytoolOut = new String(generation.getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, generation.waitFor(), keytoolOut);

        Path masterDir = root.resolve("master-tls");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0,
                "tok", CentralServer.serverTlsFactory(keystore, "testpass"), false);
        server.start();
        try {
            assertThrows(java.io.IOException.class, () -> new RemoteRecordStore(
                    "127.0.0.1", server.port(), "plain-client", 5_000, "tok", null),
                    "Plaintext clients must fail against a TLS master");
            var clientFactory = RemoteRecordStore.clientTlsFactory(keystore, "testpass");
            try (RemoteRecordStore client = new RemoteRecordStore(
                    "127.0.0.1", server.port(), "tls-client", 5_000, "tok", clientFactory)) {
                client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
                assertEquals(List.of("admin"), client.readList(Storage.EMPLOYEES, Employee.class)
                        .stream().map(Employee::username).toList());
            }
        } finally {
            server.close();
        }
    }

    @Test
    void auditTailDoesNotConsumeUnterminatedTail() throws Exception {
        Path masterDir = root.resolve("master-audit-tail");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        RemoteRecordStore client = null;
        try {
            client = new RemoteRecordStore("127.0.0.1", server.port(), "tail-test");
            client.appendEvent(Map.of("action", "AUDIT_ONE", "actor", "tail-test",
                    "timestamp", Instant.now().toString()));
            var first = client.readAuditTail(0, null);
            assertEquals(1, first.path("lines").size());
            String fileId = first.path("fileId").asText();
            long completeEnd = first.path("nextOffset").asLong();
            assertTrue(completeEnd > 0);

            Path auditFile = masterDir.resolve("events/audit.jsonl");
            Files.writeString(auditFile, "{\"action\":\"LATE\"", java.nio.file.StandardOpenOption.APPEND);
            var partial = client.readAuditTail(completeEnd, fileId);
            assertEquals(0, partial.path("lines").size(),
                    "unterminated tail must not be consumed: " + partial);
            assertEquals(completeEnd, partial.path("nextOffset").asLong());

            Files.writeString(auditFile, ",\"actor\":\"tail-test\"}\n", java.nio.file.StandardOpenOption.APPEND);
            var completed = client.readAuditTail(completeEnd, fileId);
            assertEquals(1, completed.path("lines").size());
            assertTrue(completed.path("lines").get(0).path("t").asText().contains("LATE"),
                    completed.toString());
            assertEquals(Files.size(auditFile), completed.path("nextOffset").asLong());
        } finally {
            if (client != null) {
                client.close();
            }
            server.close();
        }
    }

    @Test
    void auditTailOversizedLineDoesNotWedge() throws Exception {
        Path masterDir = root.resolve("master-audit-big");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        RemoteRecordStore client = null;
        try {
            client = new RemoteRecordStore("127.0.0.1", server.port(), "big-tail-test");
            client.appendEvent(Map.of("action", "GOOD_BEFORE", "actor", "tail-test",
                    "timestamp", Instant.now().toString()));
            Path auditFile = masterDir.resolve("events/audit.jsonl");
            String huge = "x".repeat(4 * 1024 * 1024 + 100);
            Files.writeString(auditFile,
                    huge + "\n{\"action\":\"AFTER\"}\n", java.nio.file.StandardOpenOption.APPEND);

            long offset = 0;
            String fileId = null;
            boolean sawAfter = false;
            for (int i = 0; i < 6 && !sawAfter; i++) {
                var tail = client.readAuditTail(offset, fileId);
                fileId = tail.path("fileId").asText(fileId);
                offset = tail.path("nextOffset").asLong(offset);
                for (var entry : tail.path("lines")) {
                    String text = entry.isTextual() ? entry.asText() : entry.path("t").asText("");
                    if (text.contains("AFTER")) {
                        sawAfter = true;
                    }
                }
            }
            assertTrue(sawAfter, "valid line after a >4MB line must eventually be delivered");
            assertEquals(Files.size(auditFile), offset);
        } finally {
            if (client != null) {
                client.close();
            }
            server.close();
        }
    }

    @Test
    void auditTailLegacyShapeForOldFollowers() throws Exception {
        Path masterDir = root.resolve("master-audit-legacy");
        Storage masterStorage = new Storage(masterDir);
        masterStorage.initialize();
        CentralServer server = new CentralServer(masterStorage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        RemoteRecordStore client = null;
        try {
            client = new RemoteRecordStore("127.0.0.1", server.port(), "legacy-test");
            client.appendEvent(Map.of("action", "LEGACY_ONE", "actor", "legacy-test",
                    "timestamp", Instant.now().toString()));
            client.close();
            client = null;

            try (var socket = new java.net.Socket("127.0.0.1", server.port());
                 var out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                         socket.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
                 var in = new java.io.BufferedReader(new java.io.InputStreamReader(
                         socket.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                out.write("{\"v\":1,\"op\":\"hello\",\"nodeId\":\"raw-test\",\"tokenHash\":\"\"}\n");
                out.flush();
                assertTrue(in.readLine().contains("\"ok\":true"));
                // No fileId field: pre-G5c follower shape -> plain string lines.
                out.write("{\"v\":1,\"op\":\"auditTail\",\"offset\":0}\n");
                out.flush();
                String response = in.readLine();
                var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response).path("body");
                assertTrue(body.path("lines").size() >= 1, response);
                assertTrue(body.path("lines").get(0).isTextual(),
                        "legacy followers must receive plain string lines: " + response);
                assertTrue(body.path("lines").get(0).asText().contains("LEGACY_ONE"), response);
            }
        } finally {
            if (client != null) {
                client.close();
            }
            server.close();
        }
    }

    @Test
    void nonLoopbackMasterWithoutTokenIsRefused() throws Exception {
        Storage storage = new Storage(root.resolve("master-notoken"));
        storage.initialize();
        CentralServer server = new CentralServer(storage,
                InetAddress.getByName("0.0.0.0"), 0, null);
        java.io.IOException failure = assertThrows(java.io.IOException.class, server::start);
        assertTrue(failure.getMessage().contains("LOCARIS_MASTER_TOKEN"), failure.getMessage());
        server.close();
    }
}
