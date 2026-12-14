package com.locaris.sync.jgit;

import com.locaris.modules.Logs;
import com.locaris.sync.SyncStatus;
import com.locaris.sync.SyncStatusProvider;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.URIish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Decentralized sync cycle (Phase 6 + follow-up C1/C2): commit local
 * changes, fetch the configured remote, merge FETCH_HEAD, then push.
 * Merge conflicts are quarantined immediately: <b>ours</b> is checked
 * out into the working tree (valid JSON — the node stays startable)
 * and <b>theirs</b> is preserved as a sidecar under
 * {@code backups/conflicts/} for per-file resolution from the Sync
 * screen (ours / theirs / abort merge). Nothing auto-overwrites.
 * With no remote configured, a cycle is commit-only ("local only").
 */
public final class JGitSyncService implements SyncStatusProvider, AutoCloseable {
    private final JGitRecordStore store;
    private final Git git;
    private final String nodeId;
    private final String remoteUri;
    private final String gitUsername;
    private final String gitPassword;
    private volatile SyncStatus status;
    private ScheduledExecutorService scheduler;

    JGitSyncService(JGitRecordStore store, Git git, String nodeId, String remoteUri) {
        this(store, git, nodeId, remoteUri, "", "");
    }

    JGitSyncService(JGitRecordStore store, Git git, String nodeId, String remoteUri,
                    String gitUsername, String gitPassword) {
        this.store = store;
        this.git = git;
        this.nodeId = nodeId;
        this.remoteUri = remoteUri == null ? "" : remoteUri.trim();
        this.gitUsername = gitUsername == null ? "" : gitUsername.trim();
        this.gitPassword = gitPassword == null ? "" : gitPassword;
        this.status = new SyncStatus("decentralized", nodeId, !this.remoteUri.isBlank(),
                this.remoteUri.isBlank() ? "(local only)" : this.remoteUri,
                "not synced yet", null, false, "", List.of());
    }

    /** Starts the background cycle (first run after one interval). */
    public synchronized void startScheduled(long intervalMinutes) {
        if (scheduler != null || intervalMinutes < 1) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "locaris-jgit-sync");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleAtFixedRate(() -> {
            try {
                syncNow();
            } catch (Exception | Error failure) {
                // An Error escaping scheduleAtFixedRate would silently
                // cancel every future run (same guard as the lifecycle).
                Logs.error("Scheduled JGit sync failed", failure);
            }
        }, intervalMinutes, intervalMinutes, TimeUnit.MINUTES);
    }

    @Override
    public SyncStatus status() {
        return status;
    }

    @Override
    public List<String> conflictedFiles() {
        return status.conflictedFiles();
    }

    /**
     * Startup recovery (C1): if a previous run left the repo mid-merge,
     * quarantine conflicts to ours+sidecars *before* the app touches
     * record files, so startup validation sees valid JSON and the Sync
     * screen can offer resolution.
     */
    public void recoverOnStartup() throws IOException {
        synchronized (store) {
            List<String> files = quarantineConflicts(git, store.workTree());
            if (!files.isEmpty()) {
                store.markConflict(true);
                update("merge conflict recovered at startup — resolve in the Sync screen",
                        true, String.join(", ", files), files);
            }
        }
    }

    @Override
    public void syncNow() throws IOException {
        synchronized (store) {
            try {
                var preStatus = git.status().call();
                if (!preStatus.getConflicting().isEmpty()) {
                    List<String> files = quarantineConflicts(git, store.workTree());
                    store.markConflict(true);
                    update("merge conflict — resolve the conflicting files, then sync again",
                            true, String.join(", ", files), files);
                    return;
                }
                store.commitIfDirty("locaris: sync from " + nodeId + " at " + Instant.now());
                if (remoteUri.isBlank()) {
                    update("committed locally (no remote configured)", false, "", List.of());
                    return;
                }
                ensureOrigin();
                FetchResult fetch = applyRemoteAuth(git.fetch().setRemote("origin")).call();
                ObjectId remoteHead = fetch.getAdvertisedRef("HEAD") != null
                        ? fetch.getAdvertisedRef("HEAD").getObjectId()
                        : store.repository().resolve("FETCH_HEAD");
                if (remoteHead != null && store.hasHead() && !alreadyContains(remoteHead)) {
                    MergeResult merge = git.merge().include(remoteHead).call();
                    if (merge.getMergeStatus() == MergeResult.MergeStatus.CONFLICTING) {
                        List<String> files = quarantineConflicts(git, store.workTree());
                        store.markConflict(true);
                        update("merge conflict — resolve the conflicting files, then sync again",
                                true, String.join(", ", files), files);
                        return;
                    }
                }
                var pushResults = applyRemoteAuth(git.push().setRemote("origin")).call();
                for (var result : pushResults) {
                    for (var updateEntry : result.getRemoteUpdates()) {
                        var refStatus = updateEntry.getStatus();
                        if (refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.OK
                                && refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.UP_TO_DATE
                                && refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.NOT_ATTEMPTED) {
                            throw new IOException("JGit push rejected (" + refStatus + "): "
                                    + updateEntry.getMessage());
                        }
                    }
                }
                store.markConflict(false);
                update("synced", false, "", List.of());
            } catch (Exception failure) {
                update("error: " + failure.getMessage(), store.isConflict(),
                        failure.getClass().getSimpleName(), status.conflictedFiles());
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw new IOException("JGit sync failed: " + failure.getMessage(), failure);
            }
        }
    }

    /**
     * Resolves one quarantined file. Ours is already in the working tree
     * (stage it); theirs replaces the working file from its sidecar
     * (or deletes it when theirs deleted the file) and is staged.
     * The merge completes on the next commit (syncNow/close).
     */
    @Override
    public void resolveConflict(String file, boolean takeTheirs) throws IOException {
        synchronized (store) {
            Path workTree = store.workTree();
            Path target = workTree.resolve(file).normalize();
            if (!target.startsWith(workTree)) {
                throw new IOException("Conflict path escapes the data directory: " + file);
            }
            Path sidecar = sidecarPath(workTree, file);
            if (takeTheirs) {
                if (Files.exists(sidecar)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(sidecar, target,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.deleteIfExists(target);
                }
            }
            stage(git, file);
            Files.deleteIfExists(sidecar);
            refreshConflictStatus("conflict resolved for " + file);
        }
    }

    /** Aborts the in-progress merge: hard-reset to pre-merge HEAD, drop MERGE_HEAD and sidecars. */
    @Override
    public void abortMerge() throws IOException {
        synchronized (store) {
            try {
                git.reset().setMode(ResetCommand.ResetType.HARD).call();
            } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
                throw new IOException("JGit abort merge failed: " + e.getMessage(), e);
            }
            Files.deleteIfExists(store.repository().getDirectory().toPath().resolve("MERGE_HEAD"));
            deleteSidecars(store.workTree());
            store.markConflict(false);
            update("merge aborted", false, "", List.of());
        }
    }

    private void refreshConflictStatus(String result) throws IOException {
        java.util.Set<String> conflicting;
        try {
            conflicting = new TreeSet<>(git.status().call().getConflicting());
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            throw new IOException("JGit status failed: " + e.getMessage(), e);
        }
        store.markConflict(!conflicting.isEmpty());
        List<String> files = List.copyOf(conflicting);
        update(files.isEmpty() ? result + " — sync to finish"
                        : "merge conflict — resolve the remaining files",
                !files.isEmpty(), String.join(", ", files), files);
    }

    private static void stage(Git git, String file) throws IOException {
        try {
            git.add().setUpdate(true).addFilepattern(file).call();
            git.add().addFilepattern(file).call();
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            throw new IOException("JGit stage failed for " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Quarantine (C1): for every conflicted path, preserve theirs as a
     * sidecar under {@code backups/conflicts/<path>.theirs} (gitignored
     * via {@code backups/}), write ours into the working tree, and stage
     * ours so the tree is valid JSON again. Returns the sorted
     * conflicted file list (empty when nothing was conflicted).
     */
    static List<String> quarantineConflicts(Git git, Path workTree) throws IOException {
        Repository repo = git.getRepository();
        java.util.Set<String> conflicting;
        try {
            conflicting = git.status().call().getConflicting();
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            throw new IOException("JGit status failed: " + e.getMessage(), e);
        }
        if (conflicting.isEmpty()) {
            return List.of();
        }
        DirCache cache = repo.readDirCache();
        Map<String, Map<Integer, ObjectId>> stagesByPath = new LinkedHashMap<>();
        for (int i = 0; i < cache.getEntryCount(); i++) {
            DirCacheEntry entry = cache.getEntry(i);
            stagesByPath.computeIfAbsent(entry.getPathString(), k -> new LinkedHashMap<>())
                    .put(entry.getStage(), entry.getObjectId());
        }
        List<String> files = new ArrayList<>(conflicting);
        files.sort(Comparator.naturalOrder());
        for (String file : files) {
            Map<Integer, ObjectId> stages = stagesByPath.getOrDefault(file, Map.of());
            Path target = workTree.resolve(file).normalize();
            if (!target.startsWith(workTree)) {
                throw new IOException("Conflict path escapes the data directory: " + file);
            }
            Path sidecar = sidecarPath(workTree, file);
            ObjectId theirs = stages.get(3);
            if (theirs != null) {
                Files.createDirectories(sidecar.getParent());
                Files.write(sidecar, readBlob(repo, theirs));
            } else {
                Files.deleteIfExists(sidecar);
            }
            ObjectId ours = stages.get(2);
            if (ours != null) {
                Files.createDirectories(target.getParent());
                Files.write(target, readBlob(repo, ours));
            } else {
                Files.deleteIfExists(target);
            }
            stage(git, file);
        }
        return List.copyOf(files);
    }

    static Path sidecarPath(Path workTree, String repoRelativeFile) {
        return workTree.resolve("backups/conflicts").resolve(repoRelativeFile + ".theirs");
    }

    private static byte[] readBlob(Repository repo, ObjectId id) throws IOException {
        try (ObjectReader reader = repo.newObjectReader()) {
            return reader.open(id).getBytes();
        }
    }

    private static void deleteSidecars(Path workTree) throws IOException {
        Path sidecars = workTree.resolve("backups/conflicts");
        if (Files.notExists(sidecars)) {
            return;
        }
        try (var walk = Files.walk(sidecars)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private void update(String result, boolean conflict, String detail, List<String> files) {
        status = new SyncStatus("decentralized", nodeId, !remoteUri.isBlank(),
                remoteUri.isBlank() ? "(local only)" : remoteUri,
                result, Instant.now(), conflict, detail, files);
    }

    private <C extends org.eclipse.jgit.api.TransportCommand<C, ?>> C applyRemoteAuth(C command) {
        return applyRemoteAuth(command, gitUsername, gitPassword);
    }

    /**
     * Applies env-configured remote authentication (C3): HTTPS username/
     * password credentials. Blank settings leave the command anonymous
     * (file:// remotes need neither; SSH remotes authenticate via the
     * bundled Apache SSHD transport using standard OpenSSH config).
     * Credentials come from the environment only — never persisted in
     * the synced repo (generated `.gitignore` also excludes `.env*`).
     */
    static <C extends org.eclipse.jgit.api.TransportCommand<C, ?>> C applyRemoteAuth(
            C command, String username, String password) {
        if (username != null && !username.isBlank()) {
            command.setCredentialsProvider(
                    new org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider(
                            username, password == null ? "" : password));
        }
        // SSH remotes: the ssh.apache SshSessionFactory is picked up via
        // ServiceLoader; identity/agent come from the user's standard
        // OpenSSH config (~/.ssh/config IdentityFile entries). There is
        // no supported public set-identity API in JGit 7's sshd stack,
        // so no custom env var is offered for key selection.
        return command;
    }

    private void ensureOrigin() throws Exception {
        // A repointed/new local remote may not exist as a bare repo yet.
        JGitMode.ensureBareRemote(remoteUri);
        Repository repo = git.getRepository();
        String existing = repo.getConfig().getString("remote", "origin", "url");
        if (existing == null) {
            git.remoteAdd().setName("origin").setUri(new URIish(remoteUri)).call();
        } else if (!existing.equals(remoteUri)) {
            // LOCARIS_GIT_REMOTE changed since the repo was created:
            // repoint origin instead of silently syncing to the old remote
            // while the Sync screen displays the new one.
            repo.getConfig().setString("remote", "origin", "url", remoteUri);
            repo.getConfig().save();
        }
    }

    /** True when HEAD already contains the remote head (nothing to merge). */
    private boolean alreadyContains(ObjectId remoteHead) throws IOException {
        Repository repo = store.repository();
        ObjectId head = repo.resolve("HEAD");
        if (head == null || remoteHead.equals(head)) {
            return true;
        }
        try (var walk = new org.eclipse.jgit.revwalk.RevWalk(repo)) {
            walk.markStart(walk.parseCommit(head));
            for (var commit : walk) {
                if (commit.getId().equals(remoteHead)) {
                    return true;
                }
            }
            return false;
        } catch (Exception | Error e) {
            // Conservative: attempt the merge; JGit reports ALREADY_UP_TO_DATE.
            return false;
        }
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        try {
            store.commitIfDirty("locaris: final commit from " + nodeId + " at " + Instant.now());
        } catch (Exception failure) {
            Logs.error("Final JGit commit on close failed", failure);
        }
        store.close();
    }
}
