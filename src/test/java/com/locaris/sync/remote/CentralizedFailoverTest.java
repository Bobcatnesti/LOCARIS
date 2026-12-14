package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.models.Employee;
import com.locaris.modules.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Automatic failover proof: a standby replicates the leader's records,
 * promotes itself after missed contact, clients walk candidates and
 * fence stale epochs, and a returning ex-master rejoins as a replica
 * instead of serving.
 */
class CentralizedFailoverTest {
    @TempDir
    Path root;

    private static Employee employee(String id, String username) {
        return new Employee(id, username, "Records Administrator", "Administrator", "H-" + id,
                "Records", "", true, "admin", Instant.EPOCH, "hash", "rehash", Instant.EPOCH, true);
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static InetSocketAddress endpoint(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    private static void await(String description, long deadlineMillis, BooleanSupplier condition)
            throws InterruptedException {
        long end = System.currentTimeMillis() + deadlineMillis;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        fail("Timed out waiting for: " + description);
    }

    @Test
    void clientFallsBackToSecondCandidateWhenFirstIsDown() throws Exception {
        Storage storage = new Storage(root.resolve("master"));
        storage.initialize();
        CentralServer server = new CentralServer(storage, InetAddress.getLoopbackAddress(), 0);
        server.start();
        try {
            RemoteRecordStore client = new RemoteRecordStore(
                    List.of(endpoint(freePort()), endpoint(server.port())), "client-1");
            try {
                client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
                assertEquals(List.of("admin"),
                        client.readList(Storage.EMPLOYEES, Employee.class).stream()
                                .map(Employee::username).toList());
                assertEquals("127.0.0.1:" + server.port(), client.endpoint());
            } finally {
                client.close();
            }
        } finally {
            server.close();
        }
    }

    @Test
    void clientRefusesStaleLeaderEpoch() throws Exception {
        Storage storageA = new Storage(root.resolve("a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("b"));
        storageB.initialize();
        CentralServer serverA = new CentralServer(storageA, InetAddress.getLoopbackAddress(), 0);
        serverA.setElection("leader", 5);
        serverA.start();
        CentralServer serverB = new CentralServer(storageB, InetAddress.getLoopbackAddress(), 0);
        serverB.setElection("leader", 3);
        serverB.start();
        RemoteRecordStore client = null;
        try {
            client = new RemoteRecordStore(
                    List.of(endpoint(serverA.port()), endpoint(serverB.port())), "client-1");
            assertEquals(5, client.election().path("epoch").asLong());
            serverA.close();

            RemoteRecordStore staleClient = client;
            IOException failure = assertThrows(IOException.class,
                    () -> staleClient.readList(Storage.EMPLOYEES, Employee.class));
            assertTrue(failure.getMessage().contains("Stale"),
                    "expected stale-epoch fencing, got: " + failure.getMessage());

            // The ex-master rejoining with a higher epoch is accepted again.
            serverB.setElection("leader", 6);
            assertEquals(List.of(), client.readList(Storage.EMPLOYEES, Employee.class));
        } finally {
            if (client != null) {
                client.close();
            }
            serverA.close();
            serverB.close();
        }
    }

    @Test
    void standbyPromotesOnLeaderLossAndOldMasterRejoinsAsReplica() throws Exception {
        int portA = freePort();
        int portB = freePort();
        Storage storageA = new Storage(root.resolve("a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("b"));
        storageB.initialize();

        FailoverService serviceA = new FailoverService(storageA, List.of(endpoint(portB)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService serviceB = new FailoverService(storageB, List.of(endpoint(portA)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        FailoverService returningA = null;
        RemoteRecordStore client = null;
        try {
            serviceA.startAsync();
            serviceB.startAsync();
            await("A serving as leader", 15_000, serviceA::isServingLeader);
            long epochA = serviceA.currentEpoch();

            client = new RemoteRecordStore(List.of(endpoint(portA), endpoint(portB)), "client-1");
            client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
            var policies = client.resolvePath("config", "policies.json");
            var node = client.mapper().createObjectNode();
            node.put("loanDays", 7);
            client.writeJson(policies, node);

            await("B replicated records and policies", 15_000, () -> {
                try {
                    boolean employeesCopied = storageB.readList(Storage.EMPLOYEES, Employee.class).size() == 1;
                    String policiesText = Files.readString(storageB.getDataDirectory().resolve("config/policies.json"));
                    return employeesCopied && policiesText.contains("loanDays") && policiesText.contains("7");
                } catch (Exception e) {
                    return false;
                }
            });

            serviceA.close();
            await("B promoted after leader loss", 20_000, serviceB::isServingLeader);
            assertTrue(serviceB.currentEpoch() > epochA,
                    "promoted epoch " + serviceB.currentEpoch() + " should exceed " + epochA);

            RemoteRecordStore failoverClient = client;
            await("client served by promoted B with data intact", 20_000, () -> {
                try {
                    return failoverClient.readList(Storage.EMPLOYEES, Employee.class).size() == 1;
                } catch (Exception e) {
                    return false;
                }
            });
            failoverClient.writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin"), employee("e2", "clerk.one")));
            assertEquals(List.of("admin", "clerk.one"), storageB
                    .readList(Storage.EMPLOYEES, Employee.class).stream()
                    .map(Employee::username).toList());

            // The old master returns: it must rejoin as a replica, not serve.
            returningA = new FailoverService(storageA, List.of(endpoint(portB)),
                    InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                    1_200, 150, false);
            returningA.startAsync();
            FailoverService returned = returningA;
            await("returning A replicating B's newer writes", 20_000, () -> {
                try {
                    return storageA.readList(Storage.EMPLOYEES, Employee.class).size() == 2;
                } catch (Exception e) {
                    return false;
                }
            });
            Thread.sleep(600);
            assertFalse(returned.isServingLeader(), "returning ex-master must not serve as leader");
            assertThrows(IOException.class,
                    () -> new RemoteRecordStore("127.0.0.1", portA, "probe-client", 1_500));
        } finally {
            if (client != null) {
                client.close();
            }
            if (returningA != null) {
                returningA.close();
            }
            serviceA.close();
            serviceB.close();
        }
    }

    @Test
    void leaderClaimIsPersistedAndEpochNeverRegresses() throws Exception {
        // Initial claim persists immediately.
        Path dirA = root.resolve("persist-a");
        Storage storageA = new Storage(dirA);
        storageA.initialize();
        FailoverService solo = new FailoverService(storageA, List.of(),
                InetAddress.getLoopbackAddress(), freePort(), "", "solo", null, null, true,
                1_200, 150, false);
        try {
            solo.startAsync();
            await("solo leader serving", 10_000, solo::isServingLeader);
            var electionNode = storageA.readJson(storageA.resolvePath("config", "election.json"));
            assertEquals(1, electionNode.path("epoch").asLong(),
                    "initial leader claim must be persisted, not just in memory");
        } finally {
            solo.close();
        }

        // A standby loaded with a higher persisted epoch promotes ABOVE it,
        // never below (regression would make fenced clients refuse it forever).
        int portA = freePort();
        int portB = freePort();
        Storage leaderStorage = new Storage(root.resolve("regress-a"));
        leaderStorage.initialize();
        Storage standbyStorage = new Storage(root.resolve("regress-b"));
        standbyStorage.initialize();
        var preset = standbyStorage.mapper().createObjectNode();
        preset.put("epoch", 5);
        standbyStorage.writeJson(standbyStorage.resolvePath("config", "election.json"), preset);

        FailoverService leader = new FailoverService(leaderStorage, List.of(endpoint(portB)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService standby = new FailoverService(standbyStorage, List.of(endpoint(portA)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        try {
            leader.startAsync();
            standby.startAsync();
            await("leader serving at epoch 1", 10_000, leader::isServingLeader);
            leader.close();
            await("standby promoted above its persisted epoch", 20_000, standby::isServingLeader);
            assertEquals(6, standby.currentEpoch(),
                    "promotion must exceed both the leader epoch and the persisted epoch");
            var persisted = standbyStorage.readJson(
                    standbyStorage.resolvePath("config", "election.json"));
            assertEquals(6, persisted.path("epoch").asLong());
        } finally {
            leader.close();
            standby.close();
        }
    }

    @Test
    void equalEpochClaimantsConvergeToOneLeader() throws Exception {
        int portA = freePort();
        int portB = freePort();
        Storage storageA = new Storage(root.resolve("tie-a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("tie-b"));
        storageB.initialize();
        FailoverService a = new FailoverService(storageA, List.of(endpoint(portB)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService b = new FailoverService(storageB, List.of(endpoint(portA)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, false);
        try {
            a.startAsync();
            b.startAsync();
            await("exactly one leader after tie-break", 25_000, () -> {
                int leaders = (a.isServingLeader() ? 1 : 0) + (b.isServingLeader() ? 1 : 0);
                return leaders == 1;
            });
            Thread.sleep(1_200);
            int leaders = (a.isServingLeader() ? 1 : 0) + (b.isServingLeader() ? 1 : 0);
            assertEquals(1, leaders, "equal-epoch split-brain must converge to one serving leader");
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void threeEqualClaimantsConvergeToOneLeader() throws Exception {
        int[] ports = {freePort(), freePort(), freePort()};
        FailoverService[] services = new FailoverService[3];
        try {
            for (int i = 0; i < 3; i++) {
                Storage storage = new Storage(root.resolve("tie3-" + i));
                storage.initialize();
                List<java.net.InetSocketAddress> peers = new java.util.ArrayList<>();
                for (int j = 0; j < 3; j++) {
                    if (j != i) {
                        peers.add(endpoint(ports[j]));
                    }
                }
                services[i] = new FailoverService(storage, peers,
                        InetAddress.getLoopbackAddress(), ports[i], "", "node-" + i,
                        null, null, true, 1_200, 150, false);
                services[i].startAsync();
            }
            await("exactly one leader among three equal claimants", 30_000, () -> {
                int leaders = 0;
                for (FailoverService service : services) {
                    if (service != null && service.isServingLeader()) {
                        leaders++;
                    }
                }
                return leaders == 1;
            });
            Thread.sleep(1_200);
            int leaders = 0;
            for (FailoverService service : services) {
                if (service != null && service.isServingLeader()) {
                    leaders++;
                }
            }
            assertEquals(1, leaders, "three equal claimants must converge to one serving leader");
        } finally {
            for (FailoverService service : services) {
                if (service != null) {
                    service.close();
                }
            }
        }
    }

    @Test
    void failoverConfigParsing() {
        assertEquals("standby", Config.parseCentralizedRole("standby"));
        assertThrows(IllegalArgumentException.class, () -> Config.parseCentralizedRole("boss"));
        assertEquals(List.of("10.0.0.1:6403", "[::1]:6404"),
                Config.parseMasterHosts(" 10.0.0.1:6403, [::1]:6404 "));
        assertEquals(List.of(), Config.parseMasterHosts(""));
        assertThrows(IllegalArgumentException.class, () -> Config.parseMasterHosts("10.0.0.1"));
        assertThrows(IllegalArgumentException.class, () -> Config.parseMasterHosts("10.0.0.1:x"));
        assertEquals(5_000, Config.parsePositiveLong("", 5_000, "X"));
        assertThrows(IllegalArgumentException.class, () -> Config.parsePositiveLong("0", 5_000, "X"));
        assertThrows(IllegalArgumentException.class, () -> Config.parseMasterHosts("[]:6403"));
        assertThrows(IllegalArgumentException.class, () -> Config.parseMasterHosts("ho st:6403"));
        assertEquals(List.of("host.example:6403"), Config.parseMasterHosts("host.example: 6403"));
        assertThrows(IllegalArgumentException.class,
                () -> Config.parsePositiveLong("999999999", 1_000, 60_000, "X"));

        Config config = new Config(env -> switch (env) {
            case "LOCARIS_MASTER_HOSTS" -> "127.0.0.1:7001,127.0.0.1:7002";
            case "LOCARIS_FAILOVER_TIMEOUT_MS" -> "900";
            default -> null;
        });
        assertTrue(config.masterHostsConfigured());
        assertEquals(2, config.masterCandidates().size());
        assertEquals(7002, config.masterCandidates().get(1).getPort());
        assertEquals(900, config.failoverTimeoutMillis);
        assertEquals(1_000, config.replicationIntervalMillis);
    }
}
