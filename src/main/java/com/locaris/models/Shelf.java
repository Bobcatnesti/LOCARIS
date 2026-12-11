package com.locaris.models;

import java.time.Instant;

public record Shelf(
        String id,
        String code,
        int crampedAt,
        int fullAt,
        Instant createdAt
) {
    public Shelf {
        id = id == null ? "" : id;
        code = code == null ? "" : code;
    }

    public Shelf withThresholds(int nextCrampedAt, int nextFullAt) {
        return new Shelf(id, code, nextCrampedAt, nextFullAt, createdAt);
    }
}
