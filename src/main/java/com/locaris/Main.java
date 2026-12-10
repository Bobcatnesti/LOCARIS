package com.locaris;

import java.nio.file.Path;
import java.io.IOException;

import com.locaris.modules.Logs;
import com.locaris.modules.network.PortChecker;
import com.locaris.nodes.Centralized;
import com.locaris.nodes.Decentralized;
import com.locaris.nodes.Single;

public class Main {
    public static void main(String [] args) {
        int exitCode = 0;
        try {
            Config config = new Config();
            Path logPath = Path.of(config.nodeDir).resolve("logs/locaris.log");
            Logs.initialize(logPath);
            Logs.log("Node ID: " + config.nodeId);
            Logs.log("Operating mode: " + config.mode);
            Logs.log("Data mode: " + config.dataMode);
            switch (config.mode) {
                case "single":
                    Single.start(config);
                    break;
                case "centralized": {
                    boolean portAvailable = checkPort(config);
                    if (!portAvailable) {
                        throw new IllegalStateException("Port " + config.nodePort + " is unavailable.");
                    }
                    Centralized.start();
                    break;
                }
                case "decentralized": {
                    boolean portAvailable = checkPort(config);
                    if (!portAvailable) {
                        throw new IllegalStateException("Port " + config.nodePort + " is unavailable.");
                    }
                    Decentralized.start();
                    break;
                }
                default:
                    throw new IllegalArgumentException("Unknown LOCARIS mode: " + config.mode);
            }
        } catch (Exception e) {
            Logs.error("LOCARIS failed to start", e);
            System.err.println("LOCARIS could not start: "
                    + (e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage()));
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

    private static boolean checkPort(Config config) {
        boolean available = PortChecker.isPortAvailable(config.nodeIp, config.nodePort);
        if (config.debug) {
            Logs.log("Port " + config.nodePort + " (" + config.nodeIp + "): "
                    + (available ? "Available" : "Already occupied"));
        }
        return available;
    }
}
