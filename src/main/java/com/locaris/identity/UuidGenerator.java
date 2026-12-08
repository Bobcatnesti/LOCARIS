package com.locaris.identity;

import java.util.UUID;
import java.security.SecureRandom;

public class UuidGenerator {
    private static final SecureRandom RANDOM = new SecureRandom();

    public static UUID generateV7() {
        long timestamp = System.currentTimeMillis() & 0x0000FFFFFFFFFFFFL;
        long most = (timestamp << 16) | 0x7000L | (RANDOM.nextLong() & 0x0FFFL);
        long least = RANDOM.nextLong();
        least = (least & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(most, least);
    }
}
