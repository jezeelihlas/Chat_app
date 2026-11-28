package com.lanlink.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Creates a throw-away PKCS12 key store (CN=localhost, SAN localhost/127.0.0.1) and matching trust store with keytool. */
public final class TestCertificates implements AutoCloseable {
    public static final String PASSWORD = "test-only-password";
    public final Path directory;
    public final Path keyStore;
    public final Path trustStore;

    public TestCertificates() throws Exception {
        directory = Files.createTempDirectory("synq-tls-test");
        keyStore = directory.resolve("server.p12");
        trustStore = directory.resolve("client-trust.p12");
        Path cert = directory.resolve("server.crt");
        keytool("-genkeypair", "-alias", "synq-test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", keyStore.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD, "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-noprompt");
        keytool("-exportcert", "-alias", "synq-test", "-keystore", keyStore.toString(), "-storepass", PASSWORD, "-rfc", "-file", cert.toString());
        keytool("-importcert", "-alias", "synq-test", "-file", cert.toString(), "-storetype", "PKCS12",
                "-keystore", trustStore.toString(), "-storepass", PASSWORD, "-noprompt");
    }

    private static void keytool(String... args) throws Exception {
        String exe = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "keytool.exe" : "keytool";
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", exe).toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new IOException("keytool failed: " + output);
    }

    @Override public void close() throws IOException {
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) { } });
        }
    }
}
