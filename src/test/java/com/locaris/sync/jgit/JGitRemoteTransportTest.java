package com.locaris.sync.jgit;

import com.locaris.Config;
import com.locaris.models.Employee;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.storage.ModeStores;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.command.CommandFactory;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Real-remote transport proof (C3 follow-through): the same
 * {@code ModeStores} decentralized composition used in production
 * clones and pushes over a real SSH server (embedded Apache SSHD
 * executing {@code git upload-pack}/{@code git receive-pack} with
 * public-key auth via a standard {@code ~/.ssh/config}) and over a
 * real HTTPS server ({@code git http-backend} CGI with Basic auth
 * from {@code LOCARIS_GIT_USERNAME}/{@code LOCARIS_GIT_PASSWORD}).
 * Wrong-key / wrong-password attempts must fail.
 */
class JGitRemoteTransportTest {
    @TempDir
    Path root;

    private ModeStores.Composed node(String dirName, String nodeId, String remoteUri,
                                     Map<String, String> extraEnv) throws Exception {
        Path dir = root.resolve(dirName);
        Map<String, String> env = new java.util.HashMap<>(Map.of(
                "LOCARIS_MODE", "decentralized",
                "LOCARIS_DATA_DIR", dir.toString(),
                "LOCARIS_NODE_ID", nodeId,
                "LOCARIS_GIT_REMOTE", remoteUri));
        env.putAll(extraEnv);
        Config config = new Config(env::get);
        ModeStores.Composed composed = ModeStores.create(config);
        composed.localStorage().initialize();
        return composed;
    }

    private static Employee employee(String id, String username) {
        return new Employee(id, username, "Records Administrator", "Administrator", "H-" + id,
                "Records", "", true, "admin", Instant.EPOCH, "hash", "rehash", Instant.EPOCH, true);
    }

    private Path seedBareWithCommit(String bareName) throws Exception {
        Path bare = root.resolve(bareName);
        ModeStores.Composed seed = node("seed-" + bareName, "seed", bare.toUri().toString(), Map.of());
        try {
            seed.store().writeList(Storage.EMPLOYEES, List.of(employee("e1", "admin")));
            seed.syncProvider().syncNow();
        } finally {
            if (seed.syncLifecycle() != null) {
                seed.syncLifecycle().close();
            }
        }
        return bare;
    }

    private static org.eclipse.jgit.lib.ObjectId bareHead(Path bare) throws Exception {
        try (Git git = Git.open(bare.toFile())) {
            return git.getRepository().resolve("HEAD");
        }
    }

    private static String runChecked(List<String> command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        assertEquals(0, exit, "command failed: " + command + "\n" + output);
        return output;
    }

    private static String gitExecutable() {
        try {
            runChecked(List.of("git", "--version"));
            return "git";
        } catch (Exception | AssertionError failure) {
            return null;
        }
    }

    // ---------------------------------------------------------------- SSH

    /** Runs the requested git pack command as a subprocess wired to the SSH channel. */
    private static final class GitExecCommand implements Command {
        private final List<String> argv;
        private InputStream in;
        private OutputStream out;
        private OutputStream err;
        private org.apache.sshd.server.ExitCallback callback;
        private Process process;

        GitExecCommand(List<String> argv) {
            this.argv = argv;
        }

        @Override
        public void setInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public void setOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void setErrorStream(OutputStream err) {
            this.err = err;
        }

        @Override
        public void setExitCallback(org.apache.sshd.server.ExitCallback callback) {
            this.callback = callback;
        }

        @Override
        public void start(ChannelSession channel, org.apache.sshd.server.Environment env) throws IOException {
            process = new ProcessBuilder(argv).start();
            Process running = process;
            Thread stdinPump = new Thread(() -> {
                byte[] buffer = new byte[8192];
                try (OutputStream processIn = running.getOutputStream()) {
                    int read;
                    long total = 0;
                    while ((read = in.read(buffer)) != -1) {
                        total += read;
                        processIn.write(buffer, 0, read);
                        processIn.flush();
                    }
                } catch (IOException ignored) {
                    // Channel closed; process exit reports the real status.
                }
            }, "git-ssh-stdin");
            Thread stdoutPump = new Thread(() -> pump(running.getInputStream(), out), "git-ssh-stdout");
            Thread stderrPump = new Thread(() -> pump(running.getErrorStream(), err), "git-ssh-stderr");
            stdinPump.setDaemon(true);
            stdoutPump.setDaemon(true);
            stderrPump.setDaemon(true);
            stdinPump.start();
            stdoutPump.start();
            stderrPump.start();
            new Thread(() -> {
                boolean interrupted = false;
                try {
                    int exit = running.waitFor();
                    // Drain stdout/stderr to EOF before reporting exit:
                    // reporting first lets sshd close the channel while
                    // the final pack chunk is still in the process pipe
                    // or pump buffer, truncating the clone ("Short read
                    // of block"). The stdin pump is not joined: it blocks
                    // on the channel input until the exit is reported.
                    for (Thread pumpThread : List.of(stdoutPump, stderrPump)) {
                        try {
                            pumpThread.join();
                        } catch (InterruptedException e) {
                            interrupted = true;
                        }
                    }
                    if (callback != null) {
                        callback.onExit(exit);
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "git-ssh-waiter").start();
        }

        private static void pump(InputStream from, OutputStream to) {
            // Flush per chunk: SSH channel streams buffer asynchronously,
            // and the peer waits for the advertisement before sending wants.
            byte[] buffer = new byte[8192];
            try {
                int read;
                while ((read = from.read(buffer)) != -1) {
                    to.write(buffer, 0, read);
                    to.flush();
                }
            } catch (IOException ignored) {
                // Channel gone; waiter reports process status.
            }
        }

        @Override
        public void destroy(ChannelSession channel) {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    private static Command gitCommand(String commandLine, String git) throws IOException {
        List<String> parts = new ArrayList<>(CommandFactory.split(commandLine));
        if (parts.isEmpty()) {
            throw new IOException("empty ssh command");
        }
        String program = Path.of(parts.get(0)).getFileName().toString();
        String subcommand;
        String repoArg;
        if (program.equals("git") && parts.size() >= 3) {
            subcommand = parts.get(1);
            repoArg = parts.get(2);
        } else {
            subcommand = program;
            repoArg = parts.size() >= 2 ? parts.get(1) : "";
        }
        if (!subcommand.equals("git-upload-pack") && !subcommand.equals("git-receive-pack")) {
            throw new IOException("unsupported ssh command: " + commandLine);
        }
        if (repoArg.matches("^/[A-Za-z]:/.*")) {
            repoArg = repoArg.substring(1);
        }
        // Windows git: dashed pack commands are not on PATH as `git git-upload-pack`.
        String builtin = subcommand.startsWith("git-") ? subcommand.substring(4) : subcommand;
        return new GitExecCommand(List.of(git, builtin, repoArg));
    }

    private static KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static void writePrivateKeyPem(Path file, KeyPair keyPair) throws Exception {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(keyPair.getPrivate().getEncoded());
        Files.writeString(file, "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n");
    }

    private static void installSshFactory(Path home) {
        org.eclipse.jgit.transport.SshSessionFactory.setInstance(
                new org.eclipse.jgit.transport.sshd.SshdSessionFactoryBuilder()
                        .setHomeDirectory(home.toFile())
                        .setSshDirectory(home.resolve(".ssh").toFile())
                        .build(new org.eclipse.jgit.transport.sshd.JGitKeyCache()));
    }

    private static Path sshHome(Path home, KeyPair keyPair) throws Exception {
        Path sshDir = home.resolve(".ssh");
        Files.createDirectories(sshDir);
        writePrivateKeyPem(sshDir.resolve("id_test"), keyPair);
        String config = """
                Host *
                    StrictHostKeyChecking no
                    UserKnownHostsFile %s/.ssh/known_hosts
                    IdentityFile %s/.ssh/id_test
                    IdentitiesOnly yes
                """.formatted(home.toString().replace('\\', '/'), home.toString().replace('\\', '/'));
        Files.writeString(sshDir.resolve("config"), config);
        return sshDir;
    }

    @Test
    @org.junit.jupiter.api.Timeout(value = 180, unit = java.util.concurrent.TimeUnit.SECONDS)
    void sshRemoteCloneAndPushWithPublicKeyAuth() throws Exception {
        String git = gitExecutable();
        assumeTrue(git != null, "git CLI required for the SSH pack subprocess");
        Path bare = seedBareWithCommit("ssh-bare.git");
        var headBefore = bareHead(bare);

        KeyPair keyPair = rsaKeyPair();
        Path home = root.resolve("ssh-home");
        sshHome(home, keyPair);

        SshServer server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(root.resolve("hostkey.ser")));
        server.setPublickeyAuthenticator((username, key, session) ->
                "git".equals(username)
                        && java.util.Arrays.equals(key.getEncoded(), keyPair.getPublic().getEncoded()));
        server.setPasswordAuthenticator((username, password, session) -> false);
        server.setCommandFactory((session, command) -> gitCommand(command, git));
        server.start();
        org.eclipse.jgit.transport.SshSessionFactory previousFactory =
                org.eclipse.jgit.transport.SshSessionFactory.getInstance();
        try {
            String remote = "ssh://git@127.0.0.1:" + server.getPort() + "/"
                    + bare.toString().replace('\\', '/');
            // Point JGit's SSH factory at the temp home so the standard
            // ~/.ssh/config (IdentityFile, StrictHostKeyChecking) drives auth.
            installSshFactory(home);
            ModeStores.Composed sshNode = node("ssh-node", "ssh-node", remote, Map.of());
            try {
                assertEquals(List.of("admin"), sshNode.store()
                        .readList(Storage.EMPLOYEES, Employee.class).stream()
                        .map(Employee::username).toList());
                sshNode.store().writeList(Storage.PATIENTS, List.of(new Patient(
                        "p1", "P-1", "Ssh Patient", LocalDate.of(1991, 3, 3), "", "", Instant.EPOCH)));
                sshNode.syncProvider().syncNow();
            } finally {
                if (sshNode.syncLifecycle() != null) {
                    sshNode.syncLifecycle().close();
                }
            }
            assertNotEquals(headBefore, bareHead(bare),
                    "SSH push must advance the bare remote HEAD");

            // Wrong key must be refused at clone time.
            Path badHome = root.resolve("ssh-home-bad");
            sshHome(badHome, rsaKeyPair());
            installSshFactory(badHome);
            assertThrows(IOException.class,
                    () -> node("ssh-node-bad", "ssh-node-bad", remote, Map.of()),
                    "clone with an unauthorized key must fail");
        } finally {
            org.eclipse.jgit.transport.SshSessionFactory.setInstance(previousFactory);
            server.stop(true);
        }
    }

    // -------------------------------------------------------------- HTTPS

    private static Path httpBackend(String git) throws Exception {
        String execPath = runChecked(List.of(git, "--exec-path")).trim();
        for (String name : List.of("git-http-backend.exe", "git-http-backend")) {
            Path candidate = Path.of(execPath, name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static void runHttpBackend(Path backend, Path projectRoot, String method, String pathInfo,
                                       String query, String contentType, String gitProtocol, byte[] body,
                                       java.util.function.BiConsumer<Integer, String[]> responder) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(backend.toString());
        Map<String, String> env = builder.environment();
        env.put("GIT_PROJECT_ROOT", projectRoot.toString().replace('\\', '/'));
        env.put("GIT_HTTP_EXPORT_ALL", "1");
        env.put("REQUEST_METHOD", method);
        env.put("PATH_INFO", pathInfo);
        env.put("QUERY_STRING", query == null ? "" : query);
        env.put("CONTENT_TYPE", contentType == null ? "" : contentType);
        env.put("CONTENT_LENGTH", Integer.toString(body.length));
        // Deliberately no GIT_PROTOCOL: the backend answers protocol v0
        // smart HTTP, which every JGit transport version accepts.
        env.put("REMOTE_USER", "locaris-test");
        Process process = builder.start();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        Thread stderrDrain = new Thread(() -> {
            try {
                process.getErrorStream().transferTo(stderr);
            } catch (IOException ignored) {
                // Backend stderr is diagnostic only.
            }
        }, "http-backend-stderr");
        stderrDrain.setDaemon(true);
        stderrDrain.start();
        process.getOutputStream().write(body);
        process.getOutputStream().close();
        byte[] raw = process.getInputStream().readAllBytes();
        int exit = process.waitFor();
        stderrDrain.join(2_000);
        assertEquals(0, exit, "git http-backend failed for " + pathInfo + ": "
                + stderr.toString(StandardCharsets.UTF_8));
        int split = indexOf(raw, "\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        int headerLength = 4;
        if (split < 0) {
            split = indexOf(raw, "\n\n".getBytes(StandardCharsets.UTF_8));
            headerLength = 2;
        }
        assertTrue(split >= 0, "CGI response must contain a header block");
        String headers = new String(raw, 0, split, StandardCharsets.UTF_8);
        int status = 200;
        String responseContentType = null;
        for (String line : headers.split("\r?\n")) {
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("status:")) {
                status = Integer.parseInt(line.substring("status:".length()).trim().split(" ")[0]);
            } else if (lower.startsWith("content-type:")) {
                responseContentType = line.substring("content-type:".length()).trim();
            }
        }
        byte[] payload = java.util.Arrays.copyOfRange(raw, split + headerLength, raw.length);
        responder.accept(status, new String[]{responseContentType,
                Base64.getEncoder().encodeToString(payload)});
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    @Test
    void httpsRemoteCloneAndPushWithBasicAuthAndTls() throws Exception {
        String git = gitExecutable();
        assumeTrue(git != null, "git CLI required for git http-backend");
        Path backend = httpBackend(git);
        assumeTrue(backend != null, "git-http-backend not found via git --exec-path");
        String keytool = null;
        for (String name : List.of("keytool.exe", "keytool")) {
            Path candidate = Path.of(System.getProperty("java.home"), "bin", name);
            if (Files.isRegularFile(candidate)) {
                keytool = candidate.toString();
                break;
            }
        }
        assumeTrue(keytool != null, "keytool required for the test certificate");

        Path bare = seedBareWithCommit("https-bare.git");
        var headBefore = bareHead(bare);
        Path projectRoot = bare.getParent();

        Path keystore = root.resolve("server.jks");
        Path truststore = root.resolve("client-trust.jks");
        Path cert = root.resolve("server.crt");
        runChecked(List.of(keytool, "-genkeypair", "-alias", "locaris", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "365", "-keystore", keystore.toString(), "-storepass", "changeit",
                "-keypass", "changeit", "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.1"));
        runChecked(List.of(keytool, "-exportcert", "-alias", "locaris", "-keystore", keystore.toString(),
                "-storepass", "changeit", "-file", cert.toString()));
        runChecked(List.of(keytool, "-importcert", "-noprompt", "-alias", "locaris", "-file", cert.toString(),
                "-keystore", truststore.toString(), "-storepass", "changeit"));

        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        try (var in = Files.newInputStream(keystore)) {
            ks.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(kmf.getKeyManagers(), null, null);

        String username = "locaris-user";
        String password = "s3cret-token";
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));

        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            try {
                if (!expectedAuth.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"locaris\"");
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] body = exchange.getRequestBody().readAllBytes();
                String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
                if (encoding != null && encoding.toLowerCase(java.util.Locale.ROOT).contains("gzip")) {
                    // JGit gzips smart-HTTP request bodies; CGI backends
                    // expect the identity body.
                    try (java.util.zip.GZIPInputStream gunzip =
                                 new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(body))) {
                        body = gunzip.readAllBytes();
                    }
                }
                try {
                    runHttpBackend(backend, projectRoot, exchange.getRequestMethod(),
                            exchange.getRequestURI().getPath(), exchange.getRequestURI().getRawQuery(),
                            exchange.getRequestHeaders().getFirst("Content-Type"),
                            exchange.getRequestHeaders().getFirst("Git-Protocol"), body,
                            (status, typeAndPayload) -> {
                                try {
                                    if (typeAndPayload[0] != null) {
                                        exchange.getResponseHeaders()
                                                .set("Content-Type", typeAndPayload[0]);
                                    }
                                    byte[] payload = Base64.getDecoder().decode(typeAndPayload[1]);
                                    exchange.sendResponseHeaders(status, payload.length);
                                    exchange.getResponseBody().write(payload);
                                } catch (IOException failure) {
                                    throw new RuntimeException(failure);
                                }
                            });
                } catch (Throwable failure) {
                    failure.printStackTrace();
                    try {
                        exchange.sendResponseHeaders(500, -1);
                    } catch (IOException ignored) {
                        // Response already committed; client sees the failure.
                    }
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        String remote = "https://127.0.0.1:" + server.getAddress().getPort() + "/"
                + bare.getFileName();

        String previousTrustStore = System.getProperty("javax.net.ssl.trustStore");
        String previousTrustPass = System.getProperty("javax.net.ssl.trustStorePassword");
        String previousNonProxy = System.getProperty("https.nonProxyHosts");
        try {
            System.setProperty("javax.net.ssl.trustStore", truststore.toString());
            System.setProperty("javax.net.ssl.trustStorePassword", "changeit");
            System.setProperty("https.nonProxyHosts", "127.0.0.1|localhost");

            ModeStores.Composed httpsNode = node("https-node", "https-node", remote,
                    Map.of("LOCARIS_GIT_USERNAME", username, "LOCARIS_GIT_PASSWORD", password));
            try {
                assertEquals(List.of("admin"), httpsNode.store()
                        .readList(Storage.EMPLOYEES, Employee.class).stream()
                        .map(Employee::username).toList());
                httpsNode.store().writeList(Storage.PATIENTS, List.of(new Patient(
                        "p1", "P-1", "Https Patient", LocalDate.of(1992, 4, 4), "", "", Instant.EPOCH)));
                httpsNode.syncProvider().syncNow();
            } finally {
                if (httpsNode.syncLifecycle() != null) {
                    httpsNode.syncLifecycle().close();
                }
            }
            assertNotEquals(headBefore, bareHead(bare),
                    "HTTPS push must advance the bare remote HEAD");

            assertThrows(IOException.class,
                    () -> node("https-node-bad", "https-node-bad", remote,
                            Map.of("LOCARIS_GIT_USERNAME", username, "LOCARIS_GIT_PASSWORD", "wrong")),
                    "clone with a wrong password must fail");
        } finally {
            server.stop(0);
            restoreProperty("javax.net.ssl.trustStore", previousTrustStore);
            restoreProperty("javax.net.ssl.trustStorePassword", previousTrustPass);
            restoreProperty("https.nonProxyHosts", previousNonProxy);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
