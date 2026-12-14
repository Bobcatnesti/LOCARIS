package com.locaris.sync.jgit;

import com.locaris.Config;
import com.locaris.models.Employee;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.storage.ModeStores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 6 proof: two decentralized nodes (temp dirs + one bare file://
 * remote) exchange whole-list JSON records through JGit commits, and a
 * concurrent same-file edit surfaces as a conflict instead of an
 * overwrite.
 */
class JGitDecentralizedTest {
    @TempDir
    Path root;

    private ModeStores.Composed node(String dirName, String nodeId, String remoteUri)
            throws Exception {
        Path dir = root.resolve(dirName);
        Config config = new Config(Map.of(
                "LOCARIS_MODE", "decentralized",
                "LOCARIS_DATA_DIR", dir.toString(),
                "LOCARIS_NODE_ID", nodeId,
                "LOCARIS_GIT_REMOTE", remoteUri)::get);
        ModeStores.Composed composed = ModeStores.create(config);
        composed.localStorage().initialize();
        return composed;
    }

    private static Employee employee(String id, String username, String displayName) {
        return new Employee(id, username, displayName, "Administrator", "H-" + id, "Records", "",
                true, "admin", Instant.EPOCH, "hash", "rehash", Instant.EPOCH, true);
    }

    @Test
    void twoNodesSyncThroughBareRemoteAndConflictIsSurfaced() throws Exception {
        String remote = root.resolve("bare.git").toUri().toString();
        ModeStores.Composed a = node("node-a", "node-a", remote);
        ModeStores.Composed b = null;
        try {
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "Records Administrator")));
            a.syncProvider().syncNow();
            assertTrue(Files.exists(root.resolve("bare.git/HEAD")),
                    "syncNow must create/push to the bare remote");

            b = node("node-b", "node-b", remote);
            List<Employee> cloned = b.store().readList(Storage.EMPLOYEES, Employee.class);
            assertEquals(List.of("admin"), cloned.stream().map(Employee::username).toList());

            Patient patient = new Patient("p1", "P-1", "Demo Patient",
                    LocalDate.of(1980, 1, 1), "", "", Instant.EPOCH);
            b.store().writeList(Storage.PATIENTS, List.of(patient));
            b.syncProvider().syncNow();

            a.syncProvider().syncNow();
            assertEquals(List.of("P-1"), a.store()
                    .readList(Storage.PATIENTS, Patient.class).stream()
                    .map(Patient::patientNumber).toList());

            // Concurrent same-file edits: A pushes first, B's merge conflicts.
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "A Renamed Administrator")));
            a.syncProvider().syncNow();
            b.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "B Renamed Administrator")));
            b.syncProvider().syncNow();
            assertTrue(b.syncProvider().status().conflict(),
                    "Concurrent employees.json edits must surface as a sync conflict");
            assertTrue(b.syncProvider().status().detail().contains("employees.json"),
                    b.syncProvider().status().detail());
        } finally {
            if (b != null && b.syncLifecycle() != null) {
                b.syncLifecycle().close();
            }
            if (a.syncLifecycle() != null) {
                a.syncLifecycle().close();
            }
        }
    }

    @Test
    void changedGitRemoteRepointsOriginOnSync() throws Exception {
        String remoteA = root.resolve("bare-a.git").toUri().toString();
        String remoteB = root.resolve("bare-b.git").toUri().toString();
        ModeStores.Composed a = node("node-repoint", "node-repoint", remoteA);
        try {
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "Records Administrator")));
            a.syncProvider().syncNow();

            // Same store/git, new configured remote: origin must be
            // repointed (previously the stale URL was silently kept).
            JGitRecordStore store = (JGitRecordStore) a.store();
            JGitSyncService repointed = new JGitSyncService(store, store.git(), "node-repoint", remoteB);
            repointed.syncNow();
            try (org.eclipse.jgit.api.Git bare = org.eclipse.jgit.api.Git.open(
                    root.resolve("bare-b.git").toFile())) {
                assertNotNull(bare.getRepository().resolve("HEAD"),
                        "Repointed sync must push the commit to the new remote");
            }
        } finally {
            if (a.syncLifecycle() != null) {
                a.syncLifecycle().close();
            }
        }
    }

    @Test
    void conflictQuarantineKeepsStoreReadableAndTheirsResolutionConverges() throws Exception {
        String remote = root.resolve("bare-q.git").toUri().toString();
        ModeStores.Composed a = node("node-qa", "node-qa", remote);
        ModeStores.Composed b = null;
        try {
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "Records Administrator")));
            a.syncProvider().syncNow();
            b = node("node-qb", "node-qb", remote);

            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "A Renamed Administrator")));
            a.syncProvider().syncNow();
            b.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "B Renamed Administrator")));
            b.syncProvider().syncNow();

            assertTrue(b.syncProvider().status().conflict());
            assertEquals(List.of("records/employees.json"), b.syncProvider().conflictedFiles());
            // C1 quarantine: live reads work and see OURS (valid JSON in tree).
            assertEquals("B Renamed Administrator", b.store()
                    .readList(Storage.EMPLOYEES, Employee.class).get(0).displayName());
            Path sidecar = root.resolve("node-qb/backups/conflicts/records/employees.json.theirs");
            assertTrue(Files.exists(sidecar), "Theirs must be preserved as a sidecar");
            assertTrue(Files.readString(sidecar).contains("A Renamed Administrator"));

            // C2: take theirs, then sync completes the merge and converges.
            b.syncProvider().resolveConflict("records/employees.json", true);
            assertTrue(b.syncProvider().conflictedFiles().isEmpty());
            b.syncProvider().syncNow();
            assertFalse(b.syncProvider().status().conflict());
            a.syncProvider().syncNow();
            assertEquals("A Renamed Administrator", a.store()
                    .readList(Storage.EMPLOYEES, Employee.class).get(0).displayName());
            assertEquals("A Renamed Administrator", b.store()
                    .readList(Storage.EMPLOYEES, Employee.class).get(0).displayName());
        } finally {
            if (b != null && b.syncLifecycle() != null) {
                b.syncLifecycle().close();
            }
            if (a.syncLifecycle() != null) {
                a.syncLifecycle().close();
            }
        }
    }

    @Test
    void abortMergeRestoresPreMergeState() throws Exception {
        String remote = root.resolve("bare-abort.git").toUri().toString();
        ModeStores.Composed a = node("node-aa", "node-aa", remote);
        ModeStores.Composed b = null;
        try {
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "Records Administrator")));
            a.syncProvider().syncNow();
            b = node("node-ab", "node-ab", remote);
            a.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "A Renamed Administrator")));
            a.syncProvider().syncNow();
            b.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "B Renamed Administrator")));
            b.syncProvider().syncNow();
            assertTrue(b.syncProvider().status().conflict());

            b.syncProvider().abortMerge();
            assertFalse(b.syncProvider().status().conflict());
            assertTrue(Files.notExists(root.resolve("node-ab/.git/MERGE_HEAD")));
            assertTrue(Files.notExists(
                    root.resolve("node-ab/backups/conflicts/records/employees.json.theirs")));
            assertEquals("B Renamed Administrator", b.store()
                    .readList(Storage.EMPLOYEES, Employee.class).get(0).displayName());
        } finally {
            if (b != null && b.syncLifecycle() != null) {
                b.syncLifecycle().close();
            }
            if (a.syncLifecycle() != null) {
                a.syncLifecycle().close();
            }
        }
    }

    @Test
    void sharedOwnerFilesAreGitignored() throws Exception {
        ModeStores.Composed local = node("node-owner-files", "node-owner-files", "");
        try {
            String gitignore = Files.readString(root.resolve("node-owner-files/.gitignore"));
            assertTrue(gitignore.contains("owner.json"),
                    "owner endpoint must never be committed: " + gitignore);
            assertTrue(gitignore.contains("config/owner-token.txt"),
                    "owner token must never be committed: " + gitignore);
        } finally {
            if (local.syncLifecycle() != null) {
                local.syncLifecycle().close();
            }
        }
    }

    @Test
    void localOnlyModeCommitsWithoutRemote() throws Exception {
        ModeStores.Composed local = node("node-local", "node-local", "");
        try {
            assertFalse(local.syncProvider().status().configured());
            local.store().writeList(Storage.EMPLOYEES,
                    List.of(employee("e1", "admin", "Records Administrator")));
            local.syncProvider().syncNow();
            assertTrue(local.syncProvider().status().lastResult().contains("local"),
                    local.syncProvider().status().lastResult());
            assertTrue(Files.exists(root.resolve("node-local/.git/HEAD")));
        } finally {
            if (local.syncLifecycle() != null) {
                local.syncLifecycle().close();
            }
        }
    }
}
