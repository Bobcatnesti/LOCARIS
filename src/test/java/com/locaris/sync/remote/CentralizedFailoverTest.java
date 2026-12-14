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

    private static final java.util.Set<Integer> USED_PORTS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static int freePort() throws Exception {
        // Distinct for the whole JVM: the OS may otherwise reassign a just-
        // closed ephemeral port to the next probe, making two cluster nodes
        // share one port (a node probing itself as its only peer).
        while (true) {
            int port;
            try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = socket.getLocalPort();
            }
            if (USED_PORTS.add(port)) {
                return port;
            }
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
    void standbyListenerRefusesRecordsBeforePromotion() throws Exception {
        int portA = freePort();
        int portB = freePort();
        Storage storageA = new Storage(root.resolve("listen-a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("listen-b"));
        storageB.initialize();
        FailoverService leader = new FailoverService(storageA, List.of(endpoint(portB)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService standby = new FailoverService(storageB, List.of(endpoint(portA)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        try {
            leader.startAsync();
            standby.startAsync();
            await("leader serving", 10_000, leader::isServingLeader);
            // The standby listener answers (connection succeeds) but refuses
            // record service until promotion.
            await("standby listener refusing records", 15_000, () -> {
                try (RemoteRecordStore probe = new RemoteRecordStore("127.0.0.1", portB, "probe", 1_500)) {
                    return false;
                } catch (IOException refused) {
                    return refused.getMessage() != null
                            && refused.getMessage().contains("not serving as leader");
                }
            });
            RemoteRecordStore client = new RemoteRecordStore(
                    List.of(endpoint(portA), endpoint(portB)), "client-1");
            try {
                client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
                assertEquals("127.0.0.1:" + portA, client.endpoint(),
                        "clients must be served by the leader, not the standby listener");
            } finally {
                client.close();
            }
        } finally {
            leader.close();
            standby.close();
        }
    }

    @Test
    void threeNodeQuorumStepDownGateAndRecovery() throws Exception {
        int portA = freePort();
        int portB = freePort();
        int portC = freePort();
        Storage storageA = new Storage(root.resolve("q-a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("q-b"));
        storageB.initialize();
        Storage storageC = new Storage(root.resolve("q-c"));
        storageC.initialize();
        FailoverService a = new FailoverService(storageA,
                List.of(endpoint(portB), endpoint(portC)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService b = new FailoverService(storageB,
                List.of(endpoint(portA), endpoint(portC)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        FailoverService c = new FailoverService(storageC,
                List.of(endpoint(portA), endpoint(portB)),
                InetAddress.getLoopbackAddress(), portC, "", "node-c", null, null, true,
                1_200, 150, true);
        FailoverService restarted = null;
        RemoteRecordStore client = null;
        try {
            a.startAsync();
            b.startAsync();
            c.startAsync();
            FailoverService[] all = {a, b, c};
            await("some leader emerges", 25_000, () -> {
                int leaders = 0;
                for (FailoverService s : all) {
                    if (s.isServingLeader()) {
                        leaders++;
                    }
                }
                return leaders == 1;
            });
            FailoverService leader = a.isServingLeader() ? a : b.isServingLeader() ? b : c;
            java.util.List<FailoverService> others = new java.util.ArrayList<>();
            for (FailoverService s : all) {
                if (s != leader) {
                    others.add(s);
                }
            }
            client = new RemoteRecordStore(
                    List.of(endpoint(portA), endpoint(portB), endpoint(portC)), "client-1");
            client.writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
            await("all nodes replicated", 15_000, () -> {
                try {
                    return storageA.readList(Storage.EMPLOYEES, Employee.class).size() == 1
                            && storageB.readList(Storage.EMPLOYEES, Employee.class).size() == 1
                            && storageC.readList(Storage.EMPLOYEES, Employee.class).size() == 1;
                } catch (Exception unreadable) {
                    return false;
                }
            });

            // Lose one standby: leader + other standby still form a majority.
            others.get(0).close();
            Thread.sleep(2_500);
            assertTrue(leader.isServingLeader(), "leader with quorum must keep serving");

            // Lose the second standby: quorum gone, leader steps down and
            // must not re-promote alone on the minority side.
            others.get(1).close();
            await("leader steps down without quorum", 25_000, () -> !leader.isServingLeader());
            Thread.sleep(3_000);
            assertFalse(leader.isServingLeader(),
                    "minority-side node must not promote without quorum");

            // Restore majority: bring one standby back, exactly one leader emerges.
            FailoverService other1 = others.get(0);
            Storage other1Storage = other1 == a ? storageA : other1 == b ? storageB : storageC;
            int other1Port = other1 == a ? portA : other1 == b ? portB : portC;
            String other1Id = other1 == a ? "node-a" : other1 == b ? "node-b" : "node-c";
            java.util.List<java.net.InetSocketAddress> restartedPeers =
                    new java.util.ArrayList<>(List.of(endpoint(portA), endpoint(portB), endpoint(portC)));
            restartedPeers.removeIf(e -> e.getPort() == other1Port);
            restarted = new FailoverService(other1Storage, restartedPeers,
                    InetAddress.getLoopbackAddress(), other1Port, "", other1Id,
                    null, null, true, 1_200, 150, true);
            restarted.startAsync();
            FailoverService returned = restarted;
            await("exactly one leader after quorum restored", 30_000, () ->
                    (leader.isServingLeader() ? 1 : 0) + (returned.isServingLeader() ? 1 : 0) == 1);
            assertEquals(List.of("admin"), client.readList(Storage.EMPLOYEES, Employee.class)
                    .stream().map(Employee::username).toList());
        } finally {
            if (client != null) {
                client.close();
            }
            if (restarted != null) {
                restarted.close();
            }
            a.close();
            b.close();
            c.close();
        }
    }

    @Test
    void auditLinesReplicateAndContinueAfterPromotion() throws Exception {
        int portA = freePort();
        int portB = freePort();
        Storage storageA = new Storage(root.resolve("audit-a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("audit-b"));
        storageB.initialize();
        FailoverService leader = new FailoverService(storageA, List.of(endpoint(portB)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService standby = new FailoverService(storageB, List.of(endpoint(portA)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        RemoteRecordStore client = null;
        try {
            leader.startAsync();
            standby.startAsync();
            await("A leader", 15_000, leader::isServingLeader);
            client = new RemoteRecordStore(List.of(endpoint(portA), endpoint(portB)), "client-1");
            RemoteRecordStore auditClient = client;
            auditClient.appendEvent(java.util.Map.of(
                    "action", "AUDIT_ONE", "actor", "client-1", "timestamp", Instant.now().toString()));
            auditClient.appendEvents(java.util.List.of(java.util.Map.of(
                    "action", "AUDIT_TWO", "actor", "client-1", "timestamp", Instant.now().toString())));
            await("B replicated audit lines", 15_000, () -> {
                try {
                    java.util.List<String> actions = storageB.readEvents().stream()
                            .map(event -> event.path("action").asText()).toList();
                    return actions.contains("AUDIT_ONE") && actions.contains("AUDIT_TWO")
                            && actions.indexOf("AUDIT_ONE") < actions.indexOf("AUDIT_TWO");
                } catch (Exception unreadable) {
                    return false;
                }
            });

            leader.close();
            await("B promoted", 20_000, standby::isServingLeader);
            // Appends are non-retryable by design; a ping (retryable)
            // reconnects the client onto the promoted leader first.
            auditClient.syncNow();
            auditClient.appendEvent(java.util.Map.of(
                    "action", "AUDIT_THREE", "actor", "client-1", "timestamp", Instant.now().toString()));
            java.util.List<String> actions = storageB.readEvents().stream()
                    .map(event -> event.path("action").asText()).filter(a -> a.startsWith("AUDIT_"))
                    .toList();
            assertEquals(List.of("AUDIT_ONE", "AUDIT_TWO", "AUDIT_THREE"), actions);

            // Returning ex-master: A rejoins as a follower of B and must NOT
            // replay B's file onto its own prefix (its leader-era offset was
            // synced while serving, so it resumes at AUDIT_THREE only).
            FailoverService returningA = new FailoverService(storageA, List.of(endpoint(portB)),
                    InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                    1_200, 150, true);
            returningA.startAsync();
            try {
                long deadline = System.currentTimeMillis() + 30_000;
                java.util.List<String> acts = List.of();
                while (System.currentTimeMillis() < deadline) {
                    try {
                        acts = storageA.readEvents().stream()
                                .map(event -> event.path("action").asText())
                                .filter(x -> x.startsWith("AUDIT_")).toList();
                        if (acts.equals(List.of("AUDIT_ONE", "AUDIT_TWO", "AUDIT_THREE"))) {
                            break;
                        }
                    } catch (Exception unreadable) {
                        // Keep polling with the last seen actions.
                    }
                    Thread.sleep(150);
                }
                String offsetsFile = java.nio.file.Files.exists(
                        storageA.getDataDirectory().resolve("config/audit-offsets.json"))
                        ? java.nio.file.Files.readString(
                                storageA.getDataDirectory().resolve("config/audit-offsets.json"))
                        : "(absent)";
                assertEquals(List.of("AUDIT_ONE", "AUDIT_TWO", "AUDIT_THREE"), acts,
                        "returning ex-master audit trail; A offsets file=" + offsetsFile
                                + "; A audit=" + java.nio.file.Files.readString(
                                        storageA.getDataDirectory().resolve("events/audit.jsonl"))
                                + "; B audit=" + java.nio.file.Files.readString(
                                        storageB.getDataDirectory().resolve("events/audit.jsonl")));
            } finally {
                returningA.close();
            }
        } finally {
            if (client != null) {
                client.close();
            }
            leader.close();
            standby.close();
        }
    }

    @Test
    void auditFollowerSwitchingLeadersDoesNotDuplicate() throws Exception {
        int portA = freePort();
        int portB = freePort();
        int portC = freePort();
        Storage storageA = new Storage(root.resolve("audit3-a"));
        storageA.initialize();
        Storage storageB = new Storage(root.resolve("audit3-b"));
        storageB.initialize();
        Storage storageC = new Storage(root.resolve("audit3-c"));
        storageC.initialize();
        FailoverService a = new FailoverService(storageA,
                List.of(endpoint(portB), endpoint(portC)),
                InetAddress.getLoopbackAddress(), portA, "", "node-a", null, null, true,
                1_200, 150, false);
        FailoverService b = new FailoverService(storageB,
                List.of(endpoint(portA), endpoint(portC)),
                InetAddress.getLoopbackAddress(), portB, "", "node-b", null, null, true,
                1_200, 150, true);
        FailoverService c = new FailoverService(storageC,
                List.of(endpoint(portA), endpoint(portB)),
                InetAddress.getLoopbackAddress(), portC, "", "node-c", null, null, true,
                1_200, 150, true);
        RemoteRecordStore client = null;
        try {
            a.startAsync();
            b.startAsync();
            c.startAsync();
            FailoverService[] all = {a, b, c};
            Storage[] storages = {storageA, storageB, storageC};
            await("a leader emerges", 25_000, () -> {
                int leaders = 0;
                for (FailoverService s : all) {
                    if (s.isServingLeader()) {
                        leaders++;
                    }
                }
                return leaders == 1;
            });
            int leaderIndex = a.isServingLeader() ? 0 : b.isServingLeader() ? 1 : 2;
            client = new RemoteRecordStore(
                    List.of(endpoint(portA), endpoint(portB), endpoint(portC)), "client-1");
            RemoteRecordStore auditClient = client;
            for (int i = 0; i < 10; i++) {
                auditClient.appendEvent(java.util.Map.of(
                        "action", String.format("SEQ%02d", i),
                        "actor", "client-1", "timestamp", Instant.now().toString()));
            }
            await("all audits contain SEQ00..09", 20_000, () -> {
                try {
                    for (Storage storage : storages) {
                        var actions = storage.readEvents().stream()
                                .map(event -> event.path("action").asText()).toList();
                        if (!actions.containsAll(java.util.List.of("SEQ00", "SEQ09"))) {
                            return false;
                        }
                    }
                    return true;
                } catch (Exception unreadable) {
                    return false;
                }
            });

            all[leaderIndex].close();
            await("a follower promoted", 25_000, () -> {
                int leaders = 0;
                for (int i = 0; i < 3; i++) {
                    if (i != leaderIndex && all[i].isServingLeader()) {
                        leaders++;
                    }
                }
                return leaders == 1;
            });
            auditClient.syncNow();
            for (int i = 10; i < 20; i++) {
                auditClient.appendEvent(java.util.Map.of(
                        "action", String.format("SEQ%02d", i),
                        "actor", "client-1", "timestamp", Instant.now().toString()));
            }
            int promotedIndex = -1;
            for (int i = 0; i < 3; i++) {
                if (i != leaderIndex && all[i].isServingLeader()) {
                    promotedIndex = i;
                }
            }
            int survivorIndex = 3 - leaderIndex - promotedIndex;
            FailoverService promoted = all[promotedIndex];
            Storage promotedStorage = storages[promotedIndex];
            Storage survivorStorage = storages[survivorIndex];
            await("survivor audit equals promoted leader audit (no duplicates)", 25_000, () -> {
                try {
                    var leaderActions = promotedStorage.readEvents().stream()
                            .map(event -> event.path("action").asText())
                            .filter(action -> action.startsWith("SEQ")).toList();
                    var survivorActions = survivorStorage.readEvents().stream()
                            .map(event -> event.path("action").asText())
                            .filter(action -> action.startsWith("SEQ")).toList();
                    return leaderActions.size() == 20 && leaderActions.equals(survivorActions);
                } catch (Exception unreadable) {
                    return false;
                }
            });
            assertTrue(promoted.isServingLeader());
        } finally {
            if (client != null) {
                client.close();
            }
            a.close();
            b.close();
            c.close();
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
