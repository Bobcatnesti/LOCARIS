package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.storage.ModeStores;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;

/** Centralized-client composition: a socket store to the master, no local storage. */
public final class RemoteMode {
    private RemoteMode() {
    }

    public static ModeStores.Composed create(Config config) throws IOException {
        javax.net.ssl.SSLSocketFactory tlsFactory = null;
        var candidates = config.masterCandidates();
        if (!config.tlsTruststore.isBlank()) {
            tlsFactory = RemoteRecordStore.clientTlsFactory(
                    Path.of(config.tlsTruststore), config.tlsTruststorePassword);
        } else if (!config.allowPlaintext) {
            for (var candidate : candidates) {
                if (!InetAddress.getByName(candidate.getHostString()).isLoopbackAddress()) {
                    throw new IOException("TLS truststore (LOCARIS_TLS_TRUSTSTORE) or explicit "
                            + "LOCARIS_ALLOW_PLAINTEXT=true is required for a non-loopback "
                            + "centralized master (" + candidate.getHostString() + ").");
                }
            }
        }
        RemoteRecordStore store = new RemoteRecordStore(
                candidates, config.nodeId, 30_000, config.masterToken, tlsFactory);
        return new ModeStores.Composed(store, null, store, store);
    }
}
