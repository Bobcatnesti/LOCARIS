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
 * the higher epoch. Audit lines ({@code events/audit.jsonl}) replicate
 * by persisted (fileId, offset) pair (complete lines only, G5c), so
 * following a new leader whose file extends the same prefix resumes
 * instead of replaying; divergent leaders during a partition may each
 * append, with possible duplicates across the boundary inherent to
 * append-only logs.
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
    /** Persisted audit replication state (G5c): leader file identity + byte offset. */
    private String auditFileId;
    private long auditOffset;
    private boolean auditStateLoaded;
    /** True when in-memory audit pair is ahead of the persisted file (save failed); next sync/replicate retries. */
    private boolean auditStateDirty;
    private final java.util.Set<String> auditUnsupported = new java.util.HashSet<>();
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
                        long reachable = 1 + states.stream().filter(s -> s.role() != null).count();
                        if (voterCount() >= 3 && reachable < majority()) {
                            // No quorum (e.g. just stepped down): wait as a
                            // standby (listener up) until a majority is reachable.
                            standbyLoop(null);
                        } else if (staggerBeforeClaim()) {
                            PeerState appeared = highestLeader(probePeers());
                            if (appeared != null) {
                                standbyLoop(appeared);
                            } else {
                                serveAsLeader(claim);
                            }
                        }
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

    private int voterCount() {
        return peers.size() + 1;
    }

    private int majority() {
        return voterCount() / 2 + 1;
    }

    /**
     * Starts the election-only standby listener (quorum probes reach this
     * node even before promotion). Record ops are refused by the server
     * while its role is {@code standby}; clients fence past it.
     */
    private void ensureStandbyListener() {
        if (server != null || !running) {
            return;
        }
        try {
            CentralServer listener = new CentralServer(local, bind, port,
                    token.isBlank() ? null : token, serverTls, allowPlaintext);
            listener.setElection("standby", epoch);
            listener.start();
            server = listener;
            Logs.log("Centralized standby listening for election probes on "
                    + bind.getHostAddress() + ":" + listener.port());
        } catch (IOException | RuntimeException failure) {
            Logs.error("Centralized standby listener failed to start (retrying)", failure);
        }
    }

    /**
     * Deterministic promotion stagger (G5 audit): simultaneous claimants
     * usually time out together and could both flip to leader in the same
     * instant. Sleeping endpoint-derived staggers (two slices of up to
     * timeout/2 each, re-probing between) before claiming lets the earliest
     * claimant flip first; callers then
     * re-probe and adopt it instead of also claiming.
     */
    private boolean staggerBeforeClaim() {
        // Retained for compatibility with older call sites; see staggerAndRecheck.
        return staggerAndRecheck(0) == null && running;
    }

    /**
     * Two-round promotion stagger (G5 re-audit): sleep a SHA-derived slice,
     * re-probe, sleep a second slice, re-probe again. A rival claimant that
     * flips during either slice is seen by the next probe round and adopted
     * instead of raced — a single stagger+probe still collides when probe
     * duration exceeds the stagger separation. Returns the appeared leader
     * (epoch >= minEpoch) or null to proceed; null+!running means closed.
     */
    private PeerState staggerAndRecheck(long minEpoch) {
        // Two slices of up to timeout/2 each (G6c tuning): wider separation
        // between simultaneous claimants so the second re-probe reliably
        // observes the first flip; cost is up to one extra timeout of
        // promotion latency in the worst case.
        long window = Math.max(1, timeoutMillis / 2);
        String hash = RemoteRecordStore.sha256Hex(nodeId + "|" + endpointKey(bind, port));
        long[] slices = {
                Math.floorMod(Integer.parseUnsignedInt(hash.substring(0, 8), 16), window),
                Math.floorMod(Integer.parseUnsignedInt(hash.substring(8, 16), 16), window)
        };
        for (long slice : slices) {
            if (slice > 0) {
                try {
                    Thread.sleep(slice);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            if (!running) {
                return null;
            }
            PeerState appeared = highestLeader(probePeers());
            if (appeared != null && appeared.epoch() >= minEpoch) {
                return appeared;
            }
        }
        return null;
    }

    private void standbyLoop(PeerState knownLeader) throws IOException {
        role = "standby";
        long lastContact = System.currentTimeMillis();
        long lastKnownEpoch = knownLeader != null ? knownLeader.epoch() : epoch;
        while (running) {
            ensureStandbyListener();
            boolean contacted = replicateOnce();
            if (contacted) {
                lastContact = System.currentTimeMillis();
                RemoteRecordStore currentSource = source;
                if (currentSource != null) {
                    // Hello epoch is known since connect time (before any
                    // replication pass can be observed), closing the race
                    // where the leader dies between a copied pass and the
                    // election() refresh below.
                    lastKnownEpoch = Math.max(lastKnownEpoch, currentSource.leaderEpoch());
                }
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
                if (voterCount() >= 3) {
                    // Quorum gate (G5b): a minority-side standby must not
                    // promote during a partition, and must adopt a live
                    // leader found by the same probe round.
                    List<PeerState> states = probePeers();
                    PeerState liveLeader = highestLeader(states);
                    if (liveLeader != null && liveLeader.epoch() >= lastKnownEpoch) {
                        lastKnownEpoch = Math.max(lastKnownEpoch, liveLeader.epoch());
                        closeSource();
                        lastContact = System.currentTimeMillis();
                        sleepInterval();
                        continue;
                    }
                    long reachable = 1 + states.stream().filter(s -> s.role() != null).count();
                    if (reachable < majority()) {
                        Logs.log("Centralized standby deferring promotion: only "
                                + reachable + "/" + voterCount() + " voters reachable (need "
                                + majority() + ").");
                        lastContact = System.currentTimeMillis();
                        sleepInterval();
                        continue;
                    }
                }
                PeerState appeared = staggerAndRecheck(lastKnownEpoch);
                if (!running) {
                    return;
                }
                if (appeared != null) {
                    lastKnownEpoch = Math.max(lastKnownEpoch, appeared.epoch());
                    closeSource();
                    lastContact = System.currentTimeMillis();
                    continue;
                }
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
        // Reuse the election-only standby listener when present: flipping
        // its role to leader avoids a rebind (and a second instance-lock
        // acquisition on the same data directory).
        CentralServer candidate = server;
        if (candidate == null) {
            candidate = new CentralServer(local, bind, port, token.isBlank() ? null : token,
                    serverTls, allowPlaintext);
        }
        // Persist the effective (monotonic) epoch BEFORE serving
        // records: clients hello-ing must fence at the served epoch, and
        // the on-disk epoch must never lag writes accepted at that epoch.
        // A failed bind burns one epoch number per retry cycle; harmless.
        claimEpoch = persistEpoch(claimEpoch);
        candidate.setElection("leader", claimEpoch);
        if (candidate != server) {
            candidate.start();
        }
        server = candidate;
        epoch = claimEpoch;
        role = "leader";
        syncAuditStateFromLocal();
        Logs.log("Centralized node serving as leader (epoch " + claimEpoch + ") on "
                + bind.getHostAddress() + ":" + candidate.port());
        try {
            long maxPeerEpoch = claimEpoch;
            String ownEndpoint = endpointKey(bind, candidate.port());
            long quorumLostSince = 0;
            while (running) {
                sleepInterval();
                syncAuditStateFromLocal();
                // Compare against ALL peer leaders: with >=3 equal-epoch
                // claimants, comparing only the first-listed peer can leave
                // two leaders standing forever.
                List<PeerState> states = probePeers();
                PeerState winner = null;
                long reachable = 1;
                for (PeerState peer : states) {
                    if (peer.role() != null) {
                        reachable++;
                    }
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
                // Quorum lease (G5b, >=3 voters only): a leader that cannot
                // reach a majority for a full timeout window steps down, so
                // a partitioned ex-leader stops accepting writes and the
                // majority side's standby takes over cleanly.
                if (voterCount() >= 3) {
                    if (reachable < majority()) {
                        long now = System.currentTimeMillis();
                        if (quorumLostSince == 0) {
                            quorumLostSince = now;
                        } else if (now - quorumLostSince > timeoutMillis) {
                            Logs.log("Centralized leader stepping down: quorum lost (reachable "
                                    + reachable + "/" + voterCount() + ") for over "
                                    + timeoutMillis + " ms.");
                            epoch = maxPeerEpoch;
                            persistEpoch(epoch);
                            break;
                        }
                    } else {
                        quorumLostSince = 0;
                    }
                }
            }
        } finally {
            syncAuditStateFromLocal();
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
                    // Replication is authoritative: refresh the local OCC
                    // stamp first so a locally diverged file (manual edit,
                    // restore) cannot wedge replication forever.
                    try {
                        local.readList(file, JsonNode.class);
                    } catch (IOException | RuntimeException ignored) {
                        // Unreadable local copy: the overwrite below replaces it.
                    }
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
                try {
                    local.readJson(local.resolvePath("config", PolicyService.FILE));
                } catch (IOException | RuntimeException ignored) {
                    // Unreadable local copy: overwrite below replaces it.
                }
                local.writeJson(local.resolvePath("config", PolicyService.FILE), policies);
            } catch (IOException | RuntimeException ignored) {
                // Absent on an uninitialized leader; record stamps above already proved contact.
            }
            replicateAudit(current);
            return true;
        } catch (IOException | RuntimeException failure) {
            closeSource();
            return false;
        }
    }

    /**
     * Replicates complete audit lines appended on the leader since this
     * standby's persisted (fileId, offset) pair (G5c). Keying by file
     * identity (not leader endpoint) means following a NEW leader whose
     * audit file extends the same prefix resumes at the right offset
     * instead of replaying history; persisting the pair means a service
     * restart does not replay either. Lines whose append fails locally
     * stop the batch without advancing past them; unparsable lines are
     * skipped. Old masters without the {@code auditTail} op skip audit
     * replication (logged once per endpoint).
     */
    private void replicateAudit(RemoteRecordStore current) {
        if (!loadAuditState()) {
            return;
        }
        if (auditFileId == null || "empty".equals(auditFileId)) {
            // No persisted state (e.g. this node served as leader before
            // leader-sync existed, or the state file was lost), or only the
            // stale "empty" sentinel from when the local file was empty
            // while the file itself now has lines: derive the resume point
            // from the LOCAL audit file instead of replaying the leader's
            // whole file onto our existing prefix. (Derive is a no-op for
            // a genuinely empty local file, keeping {empty, 0}.)
            deriveAuditStateFromLocal();
        }
        if (auditStateDirty) {
            // A previous save failed after in-memory state advanced;
            // persist it now so a restart resumes from the same point.
            saveAuditState();
        }
        String key = current.endpoint();
        try {
            JsonNode tail = current.readAuditTail(auditOffset, auditFileId);
            if (tail == null) {
                return;
            }
            String fileId = tail.path("fileId").asText(auditFileId);
            // New leader file identity (or leader file truncated below our
            // offset): resume from ITS start, not the old file's offset.
            long appliedOffset = java.util.Objects.equals(fileId, auditFileId)
                    && tail.path("totalBytes").asLong(0) >= auditOffset ? auditOffset : 0;
            boolean changed = false;
            int appliedSinceSave = 0;
            JsonNode linesNode = tail.path("lines");
            if (linesNode.size() > 0 && linesNode.get(0).isTextual()) {
                // Pre-G5c master (plain string lines, batch offset only):
                // append what parses; advance only on full success.
                for (JsonNode entry : linesNode) {
                    appendAuditText(entry.asText(""));
                }
                auditFileId = fileId;
                auditOffset = tail.path("nextOffset").asLong(appliedOffset);
                saveAuditState();
                return;
            }
            for (JsonNode entry : tail.path("lines")) {
                String line = entry.path("t").asText("");
                long end = entry.path("e").asLong(appliedOffset);
                if (!line.isBlank()) {
                    JsonNode event;
                    try {
                        event = local.mapper().readTree(line);
                    } catch (IOException | RuntimeException unparsable) {
                        appliedOffset = end;
                        changed = true;
                        continue;
                    }
                    if (event != null && event.isObject()) {
                        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
                        event.properties().forEach(field -> map.put(field.getKey(),
                                field.getValue() == null ? "" : field.getValue().asText("")));
                        try {
                            local.appendEvent(map);
                        } catch (IOException appendFailure) {
                            auditFileId = fileId;
                            auditOffset = appliedOffset;
                            saveAuditState();
                            Logs.error("Centralized audit replication append failed at offset "
                                    + appliedOffset + "; will retry from there", appendFailure);
                            return;
                        }
                    }
                }
                appliedOffset = end;
                changed = true;
                // Persist periodically while applying (each save fsyncs):
                // a crash replays at most one save window of lines.
                if (++appliedSinceSave >= 64) {
                    appliedSinceSave = 0;
                    auditFileId = fileId;
                    auditOffset = appliedOffset;
                    saveAuditState();
                }
            }
            long next = tail.path("nextOffset").asLong(appliedOffset);
            if (!java.util.Objects.equals(fileId, auditFileId)) {
                changed = true;
            }
            auditFileId = fileId;
            auditOffset = next;
            if (changed) {
                saveAuditState();
            }
        } catch (IOException | RuntimeException unavailable) {
            if (auditUnsupported.add(key)) {
                Logs.log("Centralized audit replication unavailable from " + key
                        + " (pre-G5c master?): " + unavailable.getMessage());
            }
        }
    }

    private void appendAuditText(String line) throws IOException {
        if (line.isBlank()) {
            return;
        }
        JsonNode event;
        try {
            event = local.mapper().readTree(line);
        } catch (IOException | RuntimeException unparsable) {
            return;
        }
        if (event != null && event.isObject()) {
            java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
            event.properties().forEach(field -> map.put(field.getKey(),
                    field.getValue() == null ? "" : field.getValue().asText("")));
            local.appendEvent(map);
        }
    }

    /**
     * While serving as leader, keep the persisted audit pair tracking the
     * local audit file (services append directly via Storage, bypassing
     * this service). Without this, a returning ex-leader resumes from a
     * stale offset and replays its own leader-era tail.
     */
    private void syncAuditStateFromLocal() {
        // Same interrupt clearing as saveAuditState: the reads here are
        // channel-based too, and this sync is the shutdown path that must
        // persist the final pair after close() interrupts the thread.
        boolean interrupted = Thread.interrupted();
        try {
            loadAuditState();
            // Hold the Storage monitor so size/head snapshot cannot straddle
            // an appendEvent (which synchronizes on the same instance).
            synchronized (local) {
                syncAuditStateFromLocalLocked();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void syncAuditStateFromLocalLocked() {
        try {
            Path auditPath = local.resolvePath("events", Storage.AUDIT);
            if (!java.nio.file.Files.isRegularFile(auditPath)) {
                return;
            }
            // Never persist a mid-line offset: effective size is just past
            // the last complete newline (a snapshot racing an append must
            // not strand the follower mid-line).
            long size = effectiveAuditSize(auditPath);
            String fid;
            if (size == 0) {
                fid = "empty";
            } else {
                byte[] head = new byte[(int) Math.min(8192, size)];
                try (var raf = new java.io.RandomAccessFile(auditPath.toFile(), "r")) {
                    int read = raf.read(head);
                    int nl = -1;
                    for (int i = 0; i < read; i++) {
                        if (head[i] == '\n') {
                            nl = i;
                            break;
                        }
                    }
                    String firstLine = new String(head, 0, nl >= 0 ? nl : read,
                            java.nio.charset.StandardCharsets.UTF_8);
                    if (firstLine.endsWith("\r")) {
                        firstLine = firstLine.substring(0, firstLine.length() - 1);
                    }
                    fid = RemoteRecordStore.sha256Hex(firstLine);
                }
            }
            if (auditStateDirty || !java.util.Objects.equals(fid, auditFileId) || size != auditOffset) {
                auditFileId = fid;
                auditOffset = size;
                saveAuditState();
            }
        } catch (IOException | RuntimeException failure) {
            Logs.error("Centralized leader audit state sync failed", failure);
        }
    }

    private void deriveAuditStateFromLocal() {
        try {
            Path auditPath = local.resolvePath("events", Storage.AUDIT);
            if (!java.nio.file.Files.isRegularFile(auditPath)) {
                return;
            }
            long size = effectiveAuditSize(auditPath);
            if (size == 0) {
                return;
            }
            byte[] head = new byte[(int) Math.min(8192, java.nio.file.Files.size(auditPath))];
            String fid;
            try (var raf = new java.io.RandomAccessFile(auditPath.toFile(), "r")) {
                int read = raf.read(head);
                int nl = -1;
                for (int i = 0; i < read; i++) {
                    if (head[i] == '\n') {
                        nl = i;
                        break;
                    }
                }
                String firstLine = new String(head, 0, nl >= 0 ? nl : read,
                        java.nio.charset.StandardCharsets.UTF_8);
                if (firstLine.endsWith("\r")) {
                    firstLine = firstLine.substring(0, firstLine.length() - 1);
                }
                fid = RemoteRecordStore.sha256Hex(firstLine);
            }
            auditFileId = fid;
            auditOffset = size;
        } catch (IOException | RuntimeException ignored) {
            // Derivation is best-effort; replication falls back to offset 0.
        }
    }

    /** File size just past the last complete newline (0 when none), scanning backwards in blocks. */
    private static long effectiveAuditSize(Path auditPath) throws IOException {
        long size = java.nio.file.Files.size(auditPath);
        if (size == 0) {
            return 0;
        }
        try (var raf = new java.io.RandomAccessFile(auditPath.toFile(), "r")) {
            for (long pos = size; pos > 0; ) {
                long chunkStart = Math.max(0, pos - 8192);
                byte[] chunk = new byte[(int) (pos - chunkStart)];
                raf.seek(chunkStart);
                raf.readFully(chunk);
                for (int i = chunk.length - 1; i >= 0; i--) {
                    if (chunk[i] == '\n') {
                        return chunkStart + i + 1;
                    }
                }
                pos = chunkStart;
            }
            return 0;
        }
    }

    private boolean loadAuditState() {
        if (auditStateLoaded) {
            return true;
        }
        try {
            JsonNode node = local.readJson(local.resolvePath("config", "audit-offsets.json"));
            auditStateLoaded = true;
            if (node != null) {
                auditFileId = node.path("fileId").asText(null);
                auditOffset = node.path("offset").asLong(0);
            }
            return true;
        } catch (IOException | RuntimeException transientFailure) {
            // Leave loaded=false: retry next pass instead of permanently
            // discarding persisted offsets after one transient read failure.
            return false;
        }
    }

    private boolean saveAuditState() {
        // A pending interrupt (close() interrupts this thread) makes NIO
        // channel writes fail with ClosedByInterruptException before a
        // byte lands; clear it for the write and restore it afterwards so
        // a shutdown-time sync can still persist the final pair.
        boolean interrupted = Thread.interrupted();
        try {
            ObjectNode node = local.mapper().createObjectNode();
            if (auditFileId == null) {
                node.putNull("fileId");
            } else {
                node.put("fileId", auditFileId);
            }
            node.put("offset", auditOffset);
            local.writeJson(local.resolvePath("config", "audit-offsets.json"), node);
            auditStateDirty = false;
            return true;
        } catch (IOException | RuntimeException failure) {
            // Keep the pair dirty: callers advanced in-memory state before
            // saving, so without a retry the disk file stays stale forever
            // (later syncs see matching in-memory values and skip saving).
            auditStateDirty = true;
            Logs.error("Centralized audit offset persist failed", failure);
            return false;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private record PeerState(InetSocketAddress endpoint, String role, long epoch) {
    }

    private List<PeerState> probePeers() {
        List<PeerState> states = new ArrayList<>();
        int probeTimeout = (int) Math.min(10_000, Math.max(1_500, intervalMillis * 4));
        for (InetSocketAddress peer : peers) {
            states.add(probePeer(peer, probeTimeout));
        }
        return states;
    }

    /**
     * Raw hello probe: returns the peer's election role/epoch from the
     * hello body for leaders AND standby listeners alike (a full
     * {@link RemoteRecordStore} connect would refuse standby-role peers
     * at fencing, making quorum reachability invisible). Old masters
     * answer hello with a null body -> leader/epoch 0.
     */
    private PeerState probePeer(InetSocketAddress peer, int timeoutMillis) {
        java.net.Socket socket = null;
        try {
            socket = clientTls != null ? clientTls.createSocket() : new java.net.Socket();
            socket.connect(peer, timeoutMillis);
            if (socket instanceof javax.net.ssl.SSLSocket ssl) {
                ssl.startHandshake();
            }
            socket.setSoTimeout(timeoutMillis);
            var hello = PROBE_MAPPER.createObjectNode();
            hello.put("v", 1);
            hello.put("op", "hello");
            hello.put("nodeId", nodeId + "-probe");
            hello.put("tokenHash", RemoteRecordStore.sha256Hex(token));
            java.io.BufferedWriter out = new java.io.BufferedWriter(
                    new java.io.OutputStreamWriter(socket.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
            // Compact single-line JSON: the server reads one line per message
            // (Storage's mapper is INDENT_OUTPUT and would break framing).
            out.write(PROBE_MAPPER.writeValueAsString(hello));
            out.newLine();
            out.flush();
            java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) {
                return new PeerState(peer, null, -1);
            }
            JsonNode response = PROBE_MAPPER.readTree(line);
            if (!response.path("ok").asBoolean(false)) {
                return new PeerState(peer, null, -1);
            }
            JsonNode body = response.get("body");
            String peerRole = body == null || body.isNull()
                    ? "leader" : body.path("role").asText("leader");
            long peerEpoch = body == null || body.isNull()
                    ? 0 : body.path("epoch").asLong(0);
            return new PeerState(peer, peerRole, peerEpoch);
        } catch (IOException | RuntimeException unreachable) {
            return new PeerState(peer, null, -1);
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // Closing anyway.
                }
            }
        }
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

    private static final com.fasterxml.jackson.databind.ObjectMapper PROBE_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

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
