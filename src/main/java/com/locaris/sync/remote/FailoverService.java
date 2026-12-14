package com.locaris.sync.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.Config;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.services.PolicyService;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Automatic centralized failover (B4 follow-through): a standby
 * replicates the leader's record files (plus {@code policies.json})
 * by stamp comparison, promotes itself with a bumped election epoch
 * after {@code LOCARIS_FAILOVER_TIMEOUT_MS} without leader contact,
 * and a serving leader that discovers a higher-epoch peer steps down.
 * Clients fence stale epochs in their hello (see
 * {@link RemoteRecordStore}), which bounds — but cannot wholly
 * eliminate — split-brain during a partition: a client that has only
 * ever seen the old leader can still write to it until it observes
 * the higher epoch. Audit-log files ({@code events/audit.jsonl}) are
 * not replicated; the promoted standby starts a fresh audit segment.
 */
public final class FailoverService implements AutoCloseable {
    static final List<String> RECORD_FILES = List.of(
            Storage.EMPLOYEES, Storage.PATIENTS, Storage.FOLDERS, Storage.SHELVES,
            Storage.LOGS, Storage.NOTIFICATIONS, Storage.REQUESTS);
    private static final String ELECTION_FILE = "election.json";

    private final Storage local;
    private final List<InetSocketAddress> peers;
    private final InetAddress bind;
    private final int port;
    private final String token;
    private final String nodeId;
    private final javax.net.ssl.SSLSocketFactory clientTls;
    private final javax.net.ssl.SSLServerSocketFactory serverTls;
    private final boolean allowPlaintext;
    private final long timeoutMillis;
    private final long intervalMillis;
    private final boolean startAsStandby;

    private volatile boolean running;
    private volatile String role = "standby";
    private volatile long epoch;
    private volatile CentralServer server;
    private volatile RemoteRecordStore source;
    private final java.util.Map<String, String> lastRemoteStamps = new java.util.HashMap<>();
    private Thread thread;

    public FailoverService(Storage local, List<InetSocketAddress> peers, InetAddress bind, int port,
                           String token, String nodeId,
                           javax.net.ssl.SSLSocketFactory clientTls,
                           javax.net.ssl.SSLServerSocketFactory serverTls, boolean allowPlaintext,
                           long timeoutMillis, long intervalMillis, boolean startAsStandby) {
        this.local = local;
        this.peers = List.copyOf(peers);
        this.bind = bind;
        this.port = port;
        this.token = token == null ? "" : token;
        this.nodeId = nodeId;
        this.clientTls = clientTls;
        this.serverTls = serverTls;
        this.allowPlaintext = allowPlaintext;
        this.timeoutMillis = timeoutMillis;
        this.intervalMillis = intervalMillis;
        this.startAsStandby = startAsStandby;
    }

    /** Wiring from node config (master/standby process entry). */
    public static FailoverService fromConfig(Config config, Storage storage) throws IOException {
        InetAddress bind = InetAddress.getByName(config.nodeIp);
        javax.net.ssl.SSLServerSocketFactory serverTls = config.tlsKeystore.isBlank() ? null
                : CentralServer.serverTlsFactory(Path.of(config.tlsKeystore), config.tlsKeystorePassword);
        javax.net.ssl.SSLSocketFactory clientTls = config.tlsTruststore.isBlank() ? null
                : RemoteRecordStore.clientTlsFactory(Path.of(config.tlsTruststore), config.tlsTruststorePassword);
        InetSocketAddress self = new InetSocketAddress(config.nodeIp, config.nodePort);
        List<InetSocketAddress> peers = new ArrayList<>();
        for (InetSocketAddress candidate : config.masterCandidates()) {
            if (!sameEndpoint(candidate, self)) {
                peers.add(candidate);
            }
        }
        return new FailoverService(storage, peers, bind, config.nodePort, config.masterToken,
                config.nodeId, clientTls, serverTls, config.allowPlaintext,
                config.failoverTimeoutMillis, config.replicationIntervalMillis,
                config.isCentralizedStandby());
    }

    /** Blocking process entry: initialize storage, run election/replication, back up on shutdown. */
    public static void startBlocking(Config config) throws IOException {
        Storage storage = new Storage(config.dataDirectory());
        storage.initialize();
        FailoverService service = fromConfig(config, storage);
        service.startAsync();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            service.close();
            try {
                service.thread.join(30_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                storage.backup();
            } catch (IOException backupFailure) {
                Logs.error("Centralized failover shutdown backup failed", backupFailure);
            }
        }, "locaris-failover-shutdown"));
        try {
            new java.util.concurrent.CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // Clear the interrupt flag so close()'s join can actually wait,
            // then restore it for embedded callers.
            boolean interrupted = Thread.interrupted();
            service.close();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public synchronized void startAsync() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::runLoop, "locaris-failover");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void close() {
        running = false;
        closeSource();
        CentralServer current = server;
        if (current != null) {
            current.close();
            server = null;
        }
        Thread worker = thread;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(30_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean isServingLeader() {
        return "leader".equals(role) && server != null;
    }

    public long currentEpoch() {
        return epoch;
    }

    public String currentRole() {
        return role;
    }

    /** Actual bound port once serving as leader, else the requested port. */
    public int port() {
        CentralServer current = server;
        return current != null ? current.port() : port;
    }

    private void runLoop() {
        epoch = loadEpoch();
        try {
            while (running) {
                try {
                    List<PeerState> states = probePeers();
                    PeerState leader = highestLeader(states);
                    if (!startAsStandby && leader == null) {
                        long claim = Math.max(epoch, highestPeerEpoch(states)) + 1;
                        serveAsLeader(claim);
                    } else if (leader != null && leader.epoch() > epoch) {
                        epoch = leader.epoch();
                        persistEpoch(epoch);
                        standbyLoop(leader);
                    } else {
                        standbyLoop(leader);
                    }
                } catch (IOException | RuntimeException failure) {
                    // A failed bind/probe must never kill election: log,
                    // settle, and re-decide next cycle (the peer occupying
                    // our port will typically show up as leader -> standby).
                    Logs.error("Centralized failover cycle failed; retrying", failure);
                }
                if (!running) {
                    break;
                }
                sleepInterval();
            }
        } finally {
            closeSource();
            CentralServer current = server;
            if (current != null) {
                current.close();
                server = null;
            }
            role = "standby";
        }
    }

    private void standbyLoop(PeerState knownLeader) throws IOException {
        role = "standby";
        long lastContact = System.currentTimeMillis();
        long lastKnownEpoch = knownLeader != null ? knownLeader.epoch() : epoch;
        while (running) {
            boolean contacted = replicateOnce();
            if (contacted) {
                lastContact = System.currentTimeMillis();
                RemoteRecordStore currentSource = source;
                if (currentSource != null) {
                    try {
                        JsonNode body = currentSource.election();
                        String peerRole = body == null ? "leader" : body.path("role").asText("leader");
                        long peerEpoch = body == null ? 0 : body.path("epoch").asLong(0);
                        if ("leader".equals(peerRole)) {
                            lastKnownEpoch = Math.max(lastKnownEpoch, peerEpoch);
                        }
                    } catch (IOException ignored) {
                        // Old masters without the election op: hello epoch (0) stands.
                    }
                }
            }
            if (!running) {
                return;
            }
            if (System.currentTimeMillis() - lastContact > timeoutMillis) {
                long claim = Math.max(lastKnownEpoch, epoch) + 1;
                Logs.log("Centralized standby promoting itself (epoch " + claim
                        + ") after " + timeoutMillis + " ms without leader contact.");
                epoch = claim;
                closeSource();
                serveAsLeader(claim);
                return;
            }
            sleepInterval();
        }
    }

    private void serveAsLeader(long claimEpoch) throws IOException {
        if (!running) {
            return;
        }
        CentralServer candidate = new CentralServer(local, bind, port, token.isBlank() ? null : token,
                serverTls, allowPlaintext);
        // Persist the effective (monotonic) epoch BEFORE binding: clients
        // hello-ing the moment the socket accepts must fence at the served
        // epoch, and the on-disk epoch must never lag writes accepted at
        // that epoch. A failed bind burns one epoch number per retry cycle;
        // that is harmless (epochs only need monotonicity).
        claimEpoch = persistEpoch(claimEpoch);
        candidate.setElection("leader", claimEpoch);
        candidate.start();
        server = candidate;
        epoch = claimEpoch;
        role = "leader";
        Logs.log("Centralized node serving as leader (epoch " + claimEpoch + ") on "
                + bind.getHostAddress() + ":" + candidate.port());
        try {
            long maxPeerEpoch = claimEpoch;
            String ownEndpoint = endpointKey(bind, candidate.port());
            while (running) {
                sleepInterval();
                // Compare against ALL peer leaders: with >=3 equal-epoch
                // claimants, comparing only the first-listed peer can leave
                // two leaders standing forever.
                PeerState winner = null;
                for (PeerState peer : probePeers()) {
                    if (!"leader".equals(peer.role())) {
                        continue;
                    }
                    maxPeerEpoch = Math.max(maxPeerEpoch, peer.epoch());
                    if (peer.epoch() > claimEpoch
                            || (peer.epoch() == claimEpoch
                            && endpointKey(peer.endpoint()).compareTo(ownEndpoint) > 0)) {
                        winner = peer;
                        break;
                    }
                }
                if (winner != null) {
                    Logs.log("Centralized leader stepping down: peer leader "
                            + endpoint(winner.endpoint()) + " epoch-holder wins.");
                    epoch = maxPeerEpoch;
                    persistEpoch(epoch);
                    break;
                }
            }
        } finally {
            candidate.close();
            if (server == candidate) {
                server = null;
            }
            if (running) {
                role = "standby";
            }
        }
    }

    /** One replication pass from the current leader; true when the leader answered. */
    private boolean replicateOnce() {
        try {
            RemoteRecordStore current = source;
            if (current == null) {
                PeerState leader = highestLeader(probePeers());
                if (leader == null) {
                    return false;
                }
                int probeTimeout = (int) Math.min(10_000, Math.max(1_500, intervalMillis * 4));
                current = new RemoteRecordStore(List.of(leader.endpoint()), nodeId + "-replica",
                        probeTimeout, token, clientTls);
                source = current;
            }
            // Two-phase pass: snapshot leader stamps, copy changed files,
            // then only remember stamps that did not move during the pass.
            // A leader compound write landing mid-pass leaves the file
            // unmarked, so the next pass re-copies it (self-healing while
            // the leader lives; a promotion inside that window can still
            // expose a torn set — documented bound).
            java.util.Map<String, String> preStamps = new java.util.HashMap<>();
            for (String file : RECORD_FILES) {
                if (!running) {
                    return false;
                }
                String remoteStamp = current.recordStamp(file);
                if (remoteStamp == null) {
                    closeSource();
                    return false;
                }
                preStamps.put(file, remoteStamp);
                // Stamps are per-directory (mtime|size), so cross-directory
                // comparison never matches; remember last-seen remote stamps.
                if (!remoteStamp.equals(lastRemoteStamps.get(file))) {
                    local.writeList(file, current.readList(file, JsonNode.class));
                }
            }
            for (String file : RECORD_FILES) {
                String postStamp = current.recordStamp(file);
                if (postStamp == null) {
                    closeSource();
                    return false;
                }
                if (postStamp.equals(preStamps.get(file))) {
                    lastRemoteStamps.put(file, postStamp);
                }
            }
            // Policies ride along every pass (remote pathStamp is null; the file is tiny).
            try {
                Path path = current.resolvePath("config", PolicyService.FILE);
                JsonNode policies = current.readJson(path);
                local.writeJson(local.resolvePath("config", PolicyService.FILE), policies);
            } catch (IOException | RuntimeException ignored) {
                // Absent on an uninitialized leader; record stamps above already proved contact.
            }
            return true;
        } catch (IOException | RuntimeException failure) {
            closeSource();
            return false;
        }
    }

    private record PeerState(InetSocketAddress endpoint, String role, long epoch) {
    }

    private List<PeerState> probePeers() {
        List<PeerState> states = new ArrayList<>();
        int probeTimeout = (int) Math.min(10_000, Math.max(1_500, intervalMillis * 4));
        for (InetSocketAddress peer : peers) {
            try (RemoteRecordStore probe = new RemoteRecordStore(List.of(peer), nodeId + "-probe",
                    probeTimeout, token, clientTls)) {
                String peerRole = "leader";
                long peerEpoch = 0;
                try {
                    JsonNode body = probe.election();
                    if (body != null && !body.isNull()) {
                        peerRole = body.path("role").asText("leader");
                        peerEpoch = body.path("epoch").asLong(0);
                    }
                } catch (IOException ignored) {
                    // Pre-election master: hello succeeded, so it serves as leader epoch 0.
                }
                states.add(new PeerState(peer, peerRole, peerEpoch));
            } catch (IOException | RuntimeException unreachable) {
                states.add(new PeerState(peer, null, -1));
            }
        }
        return states;
    }

    private static PeerState highestLeader(List<PeerState> states) {
        PeerState best = null;
        for (PeerState state : states) {
            if ("leader".equals(state.role()) && (best == null || state.epoch() > best.epoch())) {
                best = state;
            }
        }
        return best;
    }

    private static long highestPeerEpoch(List<PeerState> states) {
        long best = 0;
        for (PeerState state : states) {
            best = Math.max(best, state.epoch());
        }
        return best;
    }

    private long loadEpoch() {
        try {
            JsonNode node = local.readJson(local.resolvePath("config", ELECTION_FILE));
            return node == null ? 0 : node.path("epoch").asLong(0);
        } catch (IOException | RuntimeException missing) {
            return 0;
        }
    }

    /** Persists {@code value} monotonically (never below the loaded epoch); returns the served value. */
    private long persistEpoch(long value) {
        long target = Math.max(value, loadEpoch());
        epoch = target;
        try {
            ObjectNode node = local.mapper().createObjectNode();
            node.put("epoch", target);
            node.put("updatedAt", java.time.Instant.now().toString());
            local.writeJson(local.resolvePath("config", ELECTION_FILE), node);
        } catch (IOException | RuntimeException failure) {
            Logs.error("Centralized election epoch persist failed", failure);
        }
        return target;
    }

    /** Numeric endpoint key ({@code resolvedIP:port}) for deterministic tie-breaks across name forms. */
    static String endpointKey(InetSocketAddress address) {
        try {
            java.net.InetAddress resolved = address.getAddress();
            if (resolved != null) {
                return resolved.getHostAddress() + ":" + address.getPort();
            }
        } catch (RuntimeException unresolved) {
            // Fall through to the textual form.
        }
        return endpoint(address);
    }

    static String endpointKey(InetAddress bindAddress, int port) {
        return bindAddress.getHostAddress() + ":" + port;
    }

    private void closeSource() {
        // Stamp memory is per-leader-endpoint; a new leader starts cold.
        lastRemoteStamps.clear();
        RemoteRecordStore current = source;
        source = null;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
        }
    }

    private void sleepInterval() {
        try {
            Thread.sleep(intervalMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String endpoint(InetSocketAddress address) {
        return address.getHostString() + ":" + address.getPort();
    }

    /** Semantic endpoint equality (resolved addresses, so localhost == 127.0.0.1). */
    static boolean sameEndpoint(InetSocketAddress a, InetSocketAddress b) {
        if (a.getPort() != b.getPort()) {
            return false;
        }
        try {
            java.net.InetAddress addrA = a.getAddress();
            java.net.InetAddress addrB = b.getAddress();
            if (addrA != null && addrB != null) {
                return addrA.equals(addrB);
            }
        } catch (RuntimeException unresolved) {
            // Fall through to string comparison.
        }
        return endpoint(a).equalsIgnoreCase(endpoint(b));
    }
}
