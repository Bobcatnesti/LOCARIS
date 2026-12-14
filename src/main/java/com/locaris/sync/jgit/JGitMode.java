package com.locaris.sync.jgit;

import com.locaris.Config;
import com.locaris.modules.Storage;
import com.locaris.storage.ModeStores;
import org.eclipse.jgit.api.Git;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Decentralized composition (Phase 6): the data directory is a git
 * working tree (local init, or clone of {@code LOCARIS_GIT_REMOTE}).
 * Layout decision (POC): today's whole-list JSON files committed
 * verbatim — one unified store, multiple files; a binary DB file would
 * not merge in git. See docs/UI_ROLE_REDESIGN_PLAN.md Phase 6.
 */
public final class JGitMode {
    private JGitMode() {
    }

    public static ModeStores.Composed create(Config config) throws IOException {
        Path dataDir = config.dataDirectory();
        Files.createDirectories(dataDir);
        Git git = openOrCreateRepository(dataDir, config);
        try {
            writeGitignore(dataDir);
            Storage delegate = new Storage(dataDir);
            JGitRecordStore store = new JGitRecordStore(delegate, git, config.nodeId);
            JGitSyncService service = new JGitSyncService(store, git, config.nodeId, config.gitRemote,
                    config.gitUsername, config.gitPassword);
            // Quarantine any leftover merge conflict (ours to the tree,
            // theirs to sidecars) before storage validation runs (C1).
            service.recoverOnStartup();
            // Scheduler starts later, after storage init/seeding in
            // LocarisApplication.initialize (S12) — not here.
            return new ModeStores.Composed(store, delegate, service, service);
        } catch (IOException | RuntimeException failure) {
            git.close();
            throw failure;
        }
    }

    private static Git openOrCreateRepository(Path dataDir, Config config) throws IOException {
        String remoteUri = config.gitRemote;
        if (Files.exists(dataDir.resolve(".git"))) {
            return Git.open(dataDir.toFile());
        }
        if (remoteUri == null || remoteUri.isBlank()) {
            try {
                return Git.init().setDirectory(dataDir.toFile()).call();
            } catch (org.eclipse.jgit.api.errors.GitAPIException failure) {
                throw new IOException("JGit init failed: " + failure.getMessage(), failure);
            }
        }
        try {
            ensureBareRemote(remoteUri);
            // Clone beside the data dir, then move contents in: the data
            // dir may already hold the single-instance lock file.
            Path cloneTarget = dataDir.resolveSibling(dataDir.getFileName() + ".clone-tmp");
            deleteRecursively(cloneTarget);
            Git cloned = JGitSyncService.applyRemoteAuth(
                    Git.cloneRepository().setURI(remoteUri),
                    config.gitUsername, config.gitPassword)
                    .setDirectory(cloneTarget.toFile()).call();
            cloned.close();
            try (Stream<Path> entries = Files.list(cloneTarget)) {
                for (Path entry : entries.toList()) {
                    moveRecursively(entry, dataDir.resolve(entry.getFileName().toString()));
                }
            }
            deleteRecursively(cloneTarget);
            return Git.open(dataDir.toFile());
        } catch (Exception failure) {
            if (failure instanceof IOException io) {
                throw io;
            }
            throw new IOException("JGit clone failed: " + failure.getMessage(), failure);
        }
    }

    static void ensureBareRemote(String remoteUri) throws IOException {
        Path barePath = localPathOf(remoteUri);
        if (barePath == null || Files.exists(barePath.resolve("HEAD"))) {
            return;
        }
        try {
            Git.init().setBare(true).setDirectory(barePath.toFile()).call().close();
        } catch (Exception failure) {
            throw new IOException("Could not create bare JGit remote at " + barePath
                    + ": " + failure.getMessage(), failure);
        }
    }

    /** Local filesystem path for file:/plain-path remotes; null for other transports. */
    static Path localPathOf(String remoteUri) {
        try {
            if (remoteUri.startsWith("file:")) {
                return Path.of(URI.create(remoteUri));
            }
            if (!remoteUri.contains("://") && remoteUri.length() > 1 && remoteUri.charAt(1) == ':') {
                return Path.of(remoteUri); // Windows drive path, e.g. C:\srv\bare.git
            }
            if (!remoteUri.contains("://") && !remoteUri.contains("@")) {
                return Path.of(remoteUri);
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static void writeGitignore(Path dataDir) throws IOException {
        Path gitignore = dataDir.resolve(".gitignore");
        List<String> required = List.of(
                "locaris.lock", "logs/", "labels/", "backups/", "*.migrated", ".env", ".env.*",
                "owner.json", "config/owner-token.txt");
        if (Files.notExists(gitignore)) {
            Files.writeString(gitignore, String.join("\n", required) + "\n");
            return;
        }
        // Existing repos: append any missing patterns (notably .env*,
        // so env credentials can never be committed by a later sync).
        String existing = Files.readString(gitignore);
        List<String> present = existing.lines().map(String::trim).toList();
        List<String> missing = required.stream().filter(line -> !present.contains(line)).toList();
        if (!missing.isEmpty()) {
            String separator = existing.isEmpty() || existing.endsWith("\n") ? "" : "\n";
            Files.writeString(gitignore, separator + String.join("\n", missing) + "\n",
                    java.nio.file.StandardOpenOption.APPEND);
        }
    }

    private static void moveRecursively(Path source, Path target) throws IOException {
        if (Files.isDirectory(source)) {
            Files.createDirectories(target);
            try (Stream<Path> entries = Files.list(source)) {
                for (Path entry : entries.toList()) {
                    try {
                        moveRecursively(entry, target.resolve(entry.getFileName().toString()));
                    } catch (java.nio.file.NoSuchFileException vanished) {
                        // Transient JGit files (e.g. gc.log.lock) can appear
                        // and vanish during clone; skipping them is safe.
                    }
                }
            }
            try {
                Files.delete(source);
            } catch (java.nio.file.NoSuchFileException | java.nio.file.DirectoryNotEmptyException gone) {
                // Leftovers are cleaned by deleteRecursively on the clone target.
            }
        } else {
            try {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.NoSuchFileException vanished) {
                // Transient file vanished mid-move (see above); ignore.
            }
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || Files.notExists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
