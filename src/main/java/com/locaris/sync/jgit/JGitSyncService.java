package com.locaris.sync.jgit;

import com.locaris.modules.Logs;
import com.locaris.sync.SyncStatus;
import com.locaris.sync.SyncStatusProvider;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.URIish;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Decentralized sync cycle (Phase 6): commit local changes, fetch the
 * configured remote, merge FETCH_HEAD, then push. Merge conflicts are
 * reported in {@link SyncStatus} and left in the working tree for an
 * administrator to resolve — never silently overwritten. With no remote
 * configured, a cycle is commit-only ("local only").
 */
public final class JGitSyncService implements SyncStatusProvider, AutoCloseable {
    private final JGitRecordStore store;
    private final Git git;
    private final String nodeId;
    private final String remoteUri;
    private volatile SyncStatus status;
    private ScheduledExecutorService scheduler;

    JGitSyncService(JGitRecordStore store, Git git, String nodeId, String remoteUri) {
        this.store = store;
        this.git = git;
        this.nodeId = nodeId;
        this.remoteUri = remoteUri == null ? "" : remoteUri.trim();
        this.status = new SyncStatus("decentralized", nodeId, !this.remoteUri.isBlank(),
                this.remoteUri.isBlank() ? "(local only)" : this.remoteUri,
                "not synced yet", null, false, "");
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
    public void syncNow() throws IOException {
        synchronized (store) {
            try {
                store.commitIfDirty("locaris: sync from " + nodeId + " at " + Instant.now());
                if (remoteUri.isBlank()) {
                    update("committed locally (no remote configured)", false, "");
                    return;
                }
                ensureOrigin();
                FetchResult fetch = git.fetch().setRemote("origin").call();
                ObjectId remoteHead = fetch.getAdvertisedRef("HEAD") != null
                        ? fetch.getAdvertisedRef("HEAD").getObjectId()
                        : store.repository().resolve("FETCH_HEAD");
                if (remoteHead != null && store.hasHead() && !alreadyContains(remoteHead)) {
                    MergeResult merge = git.merge().include(remoteHead).call();
                    if (merge.getMergeStatus() == MergeResult.MergeStatus.CONFLICTING) {
                        store.markConflict(true);
                        update("merge conflict — resolve the conflicting files, "
                                        + "then sync again",
                                true, String.join(", ", merge.getConflicts().keySet()));
                        return;
                    }
                }
                var pushResults = git.push().setRemote("origin").call();
                for (var result : pushResults) {
                    for (var update : result.getRemoteUpdates()) {
                        var refStatus = update.getStatus();
                        if (refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.OK
                                && refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.UP_TO_DATE
                                && refStatus != org.eclipse.jgit.transport.RemoteRefUpdate.Status.NOT_ATTEMPTED) {
                            throw new IOException("JGit push rejected (" + refStatus + "): "
                                    + update.getMessage());
                        }
                    }
                }
                store.markConflict(false);
                update("synced", false, "");
            } catch (Exception failure) {
                update("error: " + failure.getMessage(), store.isConflict(),
                        failure.getClass().getSimpleName());
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw new IOException("JGit sync failed: " + failure.getMessage(), failure);
            }
        }
    }

    private void update(String result, boolean conflict, String detail) {
        status = new SyncStatus("decentralized", nodeId, !remoteUri.isBlank(),
                remoteUri.isBlank() ? "(local only)" : remoteUri,
                result, Instant.now(), conflict, detail);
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
