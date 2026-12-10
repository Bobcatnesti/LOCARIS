package com.locaris.models;

/** Lifecycle of a folder request. */
public enum RequestStatus {
    QUEUED,
    READY,
    RESERVED,
    FULFILLED,
    UNAVAILABLE,
    CANCELLED,
    EXPIRED;

    public boolean active() {
        return this == QUEUED || this == READY || this == RESERVED;
    }
}
