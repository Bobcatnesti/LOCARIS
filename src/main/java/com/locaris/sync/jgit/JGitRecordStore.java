package com.locaris.sync.jgit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Decentralized store (Phase 6): delegates every record operation to a
 * local {@link Storage} whose data directory is a git working tree
 * (today's whole-list JSON layout — one unified store, multiple files).
 * {@link #commitIfDirty} stages and commits whenever git status shows
 * changes, driven by {@link JGitSyncService} (schedule, manual sync,
 * shutdown). Sync conflicts are surfaced, never silently overwritten.
 */
public final class JGitRecordStore implements RecordStore, AutoCloseable {
    private final Storage delegate;
    private final Git git;
    private final String nodeId;
    private volatile boolean conflict;

    JGitRecordStore(Storage delegate, Git git, String nodeId) {
        this.delegate = delegate;
        this.git = git;
        this.nodeId = nodeId;
    }

    public Storage delegate() {
        return delegate;
    }

    Git git() {
        return git;
    }

    Repository repository() {
        return git.getRepository();
    }

    Path workTree() {
        return delegate.getDataDirectory();
    }

    boolean isConflict() {
        return conflict;
    }

    void markConflict(boolean value) {
        this.conflict = value;
    }

    PersonIdent ident() {
        return new PersonIdent(nodeId, nodeId + "@locaris.local");
    }

    @Override
    public <T> List<T> readList(String filename, Class<T> type) throws IOException {
        return delegate.readList(filename, type);
    }

    @Override
    public <T> void writeList(String filename, List<T> records) throws IOException {
        delegate.writeList(filename, records);
    }

    @Override
    public void appendEvent(Map<String, String> event) throws IOException {
        delegate.appendEvent(event);
    }

    @Override
    public void appendEvents(Collection<? extends Map<String, String>> events) throws IOException {
        delegate.appendEvents(events);
    }

    @Override
    public String recordStamp(String filename) {
        return delegate.recordStamp(filename);
    }

    @Override
    public JsonNode readJson(Path path) throws IOException {
        return delegate.readJson(path);
    }

    @Override
    public void writeJson(Path path, JsonNode data) throws IOException {
        delegate.writeJson(path, data);
    }

    @Override
    public Path resolvePath(String directory, String filename) {
        return delegate.resolvePath(directory, filename);
    }

    @Override
    public ObjectMapper mapper() {
        return delegate.mapper();
    }

    @Override
    public String pathStamp(Path path) {
        return delegate.pathStamp(path);
    }

    /**
     * Stages every non-ignored change (respecting the data-dir
     * {@code .gitignore}) and commits when the tree differs from HEAD.
     * Returns true when a commit was created.
     */
    public synchronized boolean commitIfDirty(String message) throws IOException {
        try {
            var status = git.status().call();
            boolean changes = !status.getChanged().isEmpty()
                    || !status.getAdded().isEmpty()
                    || !status.getRemoved().isEmpty()
                    || !status.getModified().isEmpty()
                    || !status.getMissing().isEmpty()
                    || !status.getUntracked().isEmpty()
                    || !status.getConflicting().isEmpty();
            if (!status.getConflicting().isEmpty()) {
                // Never commit on top of unresolved conflicts (C1): the
                // caller must quarantine/resolve first (JGitSyncService).
                throw new IOException("Cannot commit with unresolved merge conflicts: "
                        + String.join(", ", status.getConflicting()));
            }
            if (!changes) {
                return false;
            }
            git.add().setUpdate(true).addFilepattern(".").call();
            git.add().addFilepattern(".").call();
            git.commit().setAuthor(ident()).setCommitter(ident()).setMessage(message).call();
            return true;
        } catch (GitAPIException e) {
            throw new IOException("JGit commit failed: " + e.getMessage(), e);
        }
    }

    boolean hasHead() {
        try {
            return repository().resolve("HEAD") != null;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void close() {
        git.close();
    }
}
