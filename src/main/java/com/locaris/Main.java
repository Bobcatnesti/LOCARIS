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
        Config config = new Config();

        Path logPath = Path.of(config.nodeDir).resolve("logs/locaris.log");

        try {
            Logs.initialize(logPath);
            Logs.log("Node ID: " + config.nodeId);
            Logs.log("Operating mode: " + config.mode);
            boolean portAvailable = PortChecker.isPortAvailable(config.nodeIp, config.nodePort);

            if (config.debug) {
                Logs.log("Port " + config.nodePort + " (" + config.nodeIp + "): " + (portAvailable ? "Available" : "Already occupied"));
            }
            
            switch (config.mode) {
                case "single": 
                    Single.start();
                    break;
                case "centralized": 
                    if (!portAvailable) {
                        Logs.log("ERROR: Unable to start LOCARIS. Port is unavailable.");
                        return;
                    }
                    Centralized.start(); 
                    break;
                case "decentralized":
                    if (!portAvailable) {
                        Logs.log("ERROR: Unable to start LOCARIS. Port is unavailable.");
                        return;
                    }
                    Decentralized.start();
                    break;
                default:
                    throw new IllegalArgumentException("Unknown LOCARIS mode: " + config.mode);
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            try {
                Logs.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }
}