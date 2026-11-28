package com.lanlink.transfer;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** M3: SHA-256 checksum and the synchronized registry total under concurrent updates. */
class ChecksumAndRegistryTest {
    @Test void sha256MatchesTheStandardTestVectorForBytesAndFiles() throws Exception {
        String abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"; // FIPS 180-2 "abc"
        assertEquals(abc, Checksums.sha256Hex("abc".getBytes(StandardCharsets.US_ASCII)));
        Path file = Files.createTempFile("synq-sha", ".txt");
        try {
            Files.writeString(file, "abc", StandardCharsets.US_ASCII);
            assertEquals(abc, Checksums.sha256Hex(file));
        } finally {
            Files.deleteIfExists(file);
        }
        assertTrue(Checksums.isSha256Hex(abc));
        assertFalse(Checksums.isSha256Hex(abc.toUpperCase()));
        assertFalse(Checksums.isSha256Hex("abc"));
    }

    @Test void synchronizedRegistryCountsEveryByteFromFourWorkers() throws Exception {
        TransferRegistry registry = new TransferRegistry(false, 0);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Long>> futures = new ArrayList<>();
            for (int worker = 0; worker < 4; worker++) {
                String id = "t" + worker;
                Callable<Long> transfer = () -> {
                    registry.begin(id, id + ".bin", 20_000 * 3L, "a -> b");
                    long own = 0;
                    for (int chunk = 0; chunk < 20_000; chunk++) { registry.addBytes(3); own += 3; }
                    registry.complete(new TransferResult(id, "upload", id + ".bin", own, "", true, "ok", Thread.currentThread().getName(), 0), own);
                    return own;
                };
                futures.add(pool.submit(transfer));
            }
            long sum = 0;
            for (Future<Long> future : futures) sum += future.get();
            assertEquals(240_000, sum);
            assertEquals(sum, registry.totalBytes(), "no lost updates while every addBytes is synchronized");
            assertEquals(sum, registry.expectedBytes());
            assertEquals(4, registry.completedCount());
            assertEquals(0, registry.activeCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void fileNamesFromTheNetworkCannotEscapeTheDownloadFolder() {
        assertEquals("passwd", FileTransferServer.safeFileName("../../etc/passwd"));
        assertEquals("evil.txt", FileTransferServer.safeFileName("C:\\Windows\\evil.txt"));
        assertEquals("a_b_.txt", FileTransferServer.safeFileName("a<b>.txt"));
        assertEquals("file", FileTransferServer.safeFileName(".."));
    }
}
