package com.lanlink.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Registered accounts in a small local text file, one line per user:
 * {@code username TAB base64(salt) TAB base64(sha256(salt || password))}.
 * The password itself is never written anywhere.
 */
public final class UserStore {
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_-]{2,16}");
    private static final byte[] DUMMY_SALT = PasswordHasher.newSalt();

    private record User(String username, byte[] salt, byte[] hash) { }

    private final Path file;
    private final Map<String, User> users = new HashMap<>(); // key: lower-case username

    public UserStore(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] fields = line.split("\t");
                if (fields.length != 3) continue;
                Base64.Decoder decoder = Base64.getDecoder();
                users.put(fields[0].toLowerCase(Locale.ROOT), new User(fields[0], decoder.decode(fields[1]), decoder.decode(fields[2])));
            }
        }
    }

    /** @throws IllegalArgumentException with a user-facing reason if the name or password is not acceptable */
    public static void validate(String username, String password) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException("Username must be 2-16 letters, digits, '_' or '-'");
        }
        if (password == null || password.length() < 6 || password.length() > 128) {
            throw new IllegalArgumentException("Password must be 6-128 characters");
        }
    }

    /** @return false if the username is already taken (case-insensitive) */
    public synchronized boolean register(String username, String password) throws IOException {
        validate(username, password);
        String key = username.toLowerCase(Locale.ROOT);
        if (users.containsKey(key)) return false;
        byte[] salt = PasswordHasher.newSalt();
        byte[] hash = PasswordHasher.hash(salt, password);
        Base64.Encoder encoder = Base64.getEncoder();
        String line = username + "\t" + encoder.encodeToString(salt) + "\t" + encoder.encodeToString(hash) + System.lineSeparator();
        Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        users.put(key, new User(username, salt, hash));
        return true;
    }

    /** @return the stored spelling of the username if the password matches, otherwise null */
    public synchronized String verify(String username, String password) {
        User user = username == null ? null : users.get(username.toLowerCase(Locale.ROOT));
        if (user == null) {
            PasswordHasher.hash(DUMMY_SALT, password == null ? "" : password); // same work for unknown users
            return null;
        }
        return PasswordHasher.matches(password, user.salt(), user.hash()) ? user.username() : null;
    }

    public synchronized int size() {
        return users.size();
    }
}
