package com.locaris.sync.remote;

import com.locaris.Config;
import com.locaris.storage.ModeStores;

import java.io.IOException;

/** Centralized-client composition: a socket store to the master, no local storage. */
public final class RemoteMode {
    private RemoteMode() {
    }

    public static ModeStores.Composed create(Config config) throws IOException {
        RemoteRecordStore store = new RemoteRecordStore(
                config.masterHost, config.masterPort, config.nodeId);
        return new ModeStores.Composed(store, null, store, store);
    }
}
