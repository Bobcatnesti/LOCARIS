package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import com.locaris.nodes.Centralized;
import com.locaris.modules.LocarisApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
}
