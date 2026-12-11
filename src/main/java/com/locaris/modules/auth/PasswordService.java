package com.locaris.modules.auth;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public class PasswordService {
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int ITERATIONS = 120_000;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final int MIN_VERIFY_ITERATIONS = 10_000;
    private static final int MAX_VERIFY_ITERATIONS = 2_000_000;
    private static final int MAX_PASSWORD_LENGTH = 1024;
    private final SecureRandom random = new SecureRandom();

    public String hash(String password) {
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("Password must be at least 8 characters.");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Password must be at most " + MAX_PASSWORD_LENGTH + " characters.");
        }
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] derived = derive(password, salt, ITERATIONS, KEY_BITS);
        String encodedSalt = Base64.getEncoder().encodeToString(salt);
        String encodedKey = Base64.getEncoder().encodeToString(derived);
        Arrays.fill(derived, (byte) 0);
        return "pbkdf2-sha256$" + ITERATIONS + "$" + encodedSalt + "$" + encodedKey;
    }

    public boolean verify(String password, String encoded) {
        byte[] expected = null;
        byte[] actual = null;
        try {
            if (password == null || password.length() > MAX_PASSWORD_LENGTH) return false;
            String[] parts = encoded.split("\\$", -1);
            if (parts.length != 4 || !"pbkdf2-sha256".equals(parts[0])) return false;
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            expected = Base64.getDecoder().decode(parts[3]);
            if (iterations < MIN_VERIFY_ITERATIONS || iterations > MAX_VERIFY_ITERATIONS
                    || salt.length != SALT_BYTES || expected.length != KEY_BITS / 8) return false;
            actual = derive(password, salt, iterations, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (RuntimeException e) {
            return false;
        } finally {
            if (actual != null) Arrays.fill(actual, (byte) 0);
            if (expected != null) Arrays.fill(expected, (byte) 0);
        }
    }

    private static byte[] derive(String password, byte[] salt, int iterations, int bits) {
        char[] characters = password.toCharArray();
        PBEKeySpec spec = null;
        try {
            spec = new PBEKeySpec(characters, salt, iterations, bits);
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Password hashing is unavailable.", e);
        } finally {
            if (spec != null) spec.clearPassword();
            Arrays.fill(characters, '\0');
        }
    }
}
