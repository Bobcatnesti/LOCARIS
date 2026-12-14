package com.locaris;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.io.IOException;

import javax.swing.JOptionPane;

import com.locaris.modules.Logs;
import com.locaris.modules.network.PortChecker;
import com.locaris.nodes.Centralized;
import com.locaris.nodes.Decentralized;
import com.locaris.nodes.Single;

public class Main {
    public static void main(String [] args) {
        int exitCode = 0;
        try {
            // Initialize logging before parsing config so a Config failure
            // (bad LOCARIS_DATA_MODE/LOCARIS_NODE_PORT) still lands in a log
            // file; it is re-initialized to the configured path right after.
            Logs.initialize(earlyLogPath());
            Config config = new Config();
            Path logPath = config.dataDirectory().resolve("logs/locaris.log");
            Logs.initialize(logPath);
            Logs.log("Node ID: " + config.nodeId);
            Logs.log("Operating mode: " + config.mode);
            Logs.log("Data mode: " + config.dataMode);
            switch (config.mode) {
                case "single":
                    requireConsole();
                    Single.start(config);
                    break;
                case "centralized": {
                    // Only a listening master binds a port; clients connect outbound.
                    if (!config.isCentralizedClient()) {
                        boolean portAvailable = checkPort(config);
                        if (!portAvailable) {
                            throw new IllegalStateException("Port " + config.nodePort + " is unavailable.");
                        }
                    } else {
                        requireConsole();
                    }
                    Centralized.start(config);
                    break;
                }
                case "decentralized": {
                    // JGit sync uses a file/remote transport, not a local listener.
                    requireConsole();
                    Decentralized.start(config);
                    break;
                }
                default:
                    throw new IllegalArgumentException("Unknown LOCARIS mode: " + config.mode);
            }
        } catch (Exception e) {
            Logs.error("LOCARIS failed to start", e);
            String message = "LOCARIS could not start: "
                    + (e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage());
            System.err.println(message);
            if (!com.locaris.modules.LocarisApplication.hasInteractiveTerminal()) {
                // No terminal to show the message on (e.g. double-clicked
                // jar): surface it as a desktop dialog instead. Skipped
                // automatically in headless environments (CI, services).
                showWarningDialog(message);
            }
            exitCode = 1;
        } finally {
            try {
                Logs.close();
            } catch (IOException e) {
                System.err.println("LOCARIS could not close its log file: " + e.getMessage());
                exitCode = 1;
            }
        }
        if (exitCode != 0) System.exit(exitCode);
    }

    /** Best-effort desktop dialog for failures that happen with no terminal. */
    private static void showWarningDialog(String message) {
        String optOut = System.getenv("LOCARIS_NO_DIALOG");
        String trimmedOptOut = optOut == null ? null : optOut.trim();
        if ("1".equals(trimmedOptOut) || "true".equalsIgnoreCase(trimmedOptOut)) {
            return;
        }
        String ci = System.getenv("CI");
        if ("true".equalsIgnoreCase(ci == null ? null : ci.trim())) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            // Auto-dismiss after 20s so a redirected/desktop automation run
            // can never hang forever on an unanswered dialog.
            java.util.concurrent.CountDownLatch dismissed = new java.util.concurrent.CountDownLatch(1);
            javax.swing.SwingUtilities.invokeLater(() -> {
                var pane = new JOptionPane(message, JOptionPane.WARNING_MESSAGE);
                var dialog = pane.createDialog(null, "LOCARIS");
                var timer = new javax.swing.Timer(20_000, event -> dialog.dispose());
                timer.setRepeats(false);
                timer.start();
                dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                    @Override
                    public void windowClosed(java.awt.event.WindowEvent e) {
                        dismissed.countDown();
                    }
                });
                dialog.setVisible(true);
            });
            dismissed.await(25, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // Stderr and the log file already carry the message.
        }
    }

    /**
     * Best-effort log location usable before {@link Config} is parsed.
     * Mirrors {@link Config#dataDirectory()}'s default (beside the
     * artifact) so pre-Config failures land in the same data dir's log
     * instead of a stray {@code ./data} under the working directory.
     */
    /**
     * Refuses TUI modes before any initialization/seeding when there is
     * no interactive terminal (audit suspected #2): the run()-time check
     * in LocarisApplication remains as a backstop for embedded callers.
     */
    private static void requireConsole() {
        if (!com.locaris.modules.LocarisApplication.hasInteractiveTerminal()) {
            throw new IllegalStateException(com.locaris.modules.LocarisApplication.NO_TERMINAL_MESSAGE);
        }
    }

    private static Path earlyLogPath() {
        String configured = Config.trimmedDataDir(System.getenv("LOCARIS_DATA_DIR"));
        Path base;
        if (configured != null) {
            base = Path.of(configured);
        } else {
            Path besideArtifact = Config.defaultDataDirBesideCodeSource();
            base = besideArtifact != null ? besideArtifact : Path.of("data");
        }
        return base.resolve("logs/locaris.log");
    }

    private static boolean checkPort(Config config) {
        boolean available = PortChecker.isPortAvailable(config.nodeIp, config.nodePort);
        if (config.debug) {
            Logs.log("Port " + config.nodePort + " (" + config.nodeIp + "): "
                    + (available ? "Available" : "Already occupied"));
        }
        return available;
    }
}
