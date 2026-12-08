package com.locaris.modules.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

public class PortChecker {
    public static boolean isPortAvailable(String ip, int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(ip, port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
