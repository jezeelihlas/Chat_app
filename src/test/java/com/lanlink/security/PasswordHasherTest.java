package com.lanlink.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** M5: salted SHA-256 hashing and the account file never containing a password. */
class PasswordHasherTest {
    @Test void samePasswordWithDifferentSaltsGivesDifferentHashes() {
        byte[] saltA = PasswordHasher.newSalt(), saltB = PasswordHasher.newSalt();
        assertEquals(16, saltA.length);
        assertFalse(java.util.Arrays.equals(saltA, saltB));
        byte[] hashA = PasswordHasher.hash(saltA, "correct horse");
        byte[] hashB = PasswordHasher.hash(saltB, "correct horse");
        assertEquals(32, hashA.length, "SHA-256 output");
        assertFalse(java.util.Arrays.equals(hashA, hashB), "salt makes equal passwords hash differently");
        assertTrue(PasswordHasher.matches("correct horse", saltA, hashA));
        assertFalse(PasswordHasher.matches("correct horse!", saltA, hashA));
    }

    @Test void userStoreKeepsOnlySaltAndHashAndSurvivesARestart() throws Exception {
        Path file = Files.createTempFile("synq-users", ".db");
        Files.delete(file);
        try {
            UserStore users = new UserStore(file);
            assertTrue(users.register("Nimal", "s3cret-pass"));
            assertFalse(users.register("nimal", "other-pass"), "usernames are unique ignoring case");
            assertThrows(IllegalArgumentException.class, () -> users.register("x", "s3cret-pass"));
            assertThrows(IllegalArgumentException.class, () -> users.register("short", "123"));

            String stored = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(stored.contains("s3cret-pass"), "plain-text password must never be written");
            assertEquals(3, stored.trim().split("\t").length, "username, salt, hash");

            UserStore reloaded = new UserStore(file);
            assertEquals("Nimal", reloaded.verify("NIMAL", "s3cret-pass"));
            assertNull(reloaded.verify("Nimal", "wrong-pass"));
            assertNull(reloaded.verify("nobody", "s3cret-pass"));
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
