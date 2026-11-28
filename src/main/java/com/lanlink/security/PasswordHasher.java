package com.lanlink.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Salted SHA-256 password hashing.
 * A fresh 16-byte random salt per user means two users with the same password get different
 * hashes and precomputed (rainbow) tables are useless. Only salt + hash are stored, never the password.
 *
 * Note: production systems use a deliberately slow function (PBKDF2, bcrypt, Argon2);
 * plain SHA-256 is used here to match the module's MessageDigest material.
 */
public final class PasswordHasher {
    public static final int SALT_BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() { }

    public static byte[] newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt); // cryptographically strong random bytes
        return salt;
    }

    public static byte[] hash(byte[] salt, String password) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            sha256.update(salt);
            sha256.update(password.getBytes(StandardCharsets.UTF_8));
            return sha256.digest(); // 32 bytes
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", impossible);
        }
    }

    /** Constant-time comparison, so response timing does not reveal how many bytes matched. */
    public static boolean matches(String password, byte[] salt, byte[] expectedHash) {
        return MessageDigest.isEqual(hash(salt, password), expectedHash);
    }
}
