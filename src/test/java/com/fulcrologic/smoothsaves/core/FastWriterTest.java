package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Spec test 7: fast writer equals the vanilla byte loop, replaces atomically, fails safely. */
class FastWriterTest {
    @TempDir
    Path dir;

    /** ChunkSaveWorker.writeBufferToDisk's loop: bos.write(buffer.get(i)) for i < capacity. */
    static void vanillaLoop(File f, ByteBuffer backing, int start, int capacity) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f); BufferedOutputStream bos = new BufferedOutputStream(fos)) {
            for (int i = 0; i < capacity; i++) {
                bos.write(backing.get(start + i));
            }
        }
    }

    @Test
    void outputIsByteIdenticalToTheVanillaLoopForRandomBuffers() throws IOException {
        Random rnd = new Random(20261215);
        int[] sizes = {0, 1, 2, 8191, 8192, 8193, 65_536, 1_000_003, 3_333_333};
        int n = 0;
        for (int size : sizes) {
            for (int rep = 0; rep < 3; rep++) {
                // A pooled buffer is a window [start, start+capacity) of a larger shared buffer.
                int start = rnd.nextInt(1000);
                byte[] backingBytes = new byte[start + size + rnd.nextInt(1000)];
                rnd.nextBytes(backingBytes);
                ByteBuffer backing = ByteBuffer.wrap(backingBytes);
                Path ours = dir.resolve("ours-" + n + ".bin");
                File theirs = dir.resolve("vanilla-" + n + ".bin").toFile();
                vanillaLoop(theirs, backing, start, size);
                FastWriter.write(ours, backing.slice(start, size)); // == ByteBufferPooledObject.slice()
                assertArrayEquals(Files.readAllBytes(theirs.toPath()), Files.readAllBytes(ours), "size " + size);
                assertFalse(Files.exists(dir.resolve("ours-" + n + ".bin" + FastWriter.TMP_SUFFIX)));
                n++;
            }
        }
    }

    @Test
    void timingOfATypicalHotSaveBatch() throws IOException {
        // Roughly the other files of one hot save: a few small ones and metacell/animal files.
        int[] sizes = {200, 1_000, 4_000, 16_000, 64_000, 64_000, 250_000, 1_000_000};
        byte[] data = new byte[1_000_000];
        new Random(9).nextBytes(data);
        long[] t = new long[20];
        for (int rep = 0; rep < t.length; rep++) {
            long t0 = System.nanoTime();
            for (int k = 0; k < sizes.length; k++) {
                FastWriter.write(dir.resolve("f" + k + ".bin"), ByteBuffer.wrap(data, 0, sizes[k]));
            }
            t[rep] = System.nanoTime() - t0;
        }
        java.util.Arrays.sort(t);
        System.out.println("[fast writer] 8 files (1.4 MB) written, flushed and renamed: median " + Log.ms(t[t.length / 2])
                + ", max " + Log.ms(t[t.length - 1]) + " (World Streamer thread)");
    }

    @Test
    void replacesAnExistingFileAtomicallyWithANewInode() throws IOException {
        Path p = dir.resolve("map_animals.bin");
        Files.write(p, new byte[]{1, 2, 3});
        Object key = Files.readAttributes(p, BasicFileAttributes.class).fileKey();
        byte[] next = new byte[100_000];
        new Random(1).nextBytes(next);
        FastWriter.write(p, ByteBuffer.wrap(next));
        assertArrayEquals(next, Files.readAllBytes(p));
        assertNotEquals(key, Files.readAttributes(p, BasicFileAttributes.class).fileKey(), "renamed over, not rewritten in place");
    }

    @Test
    void failureToCreateTheTemporaryFileLeavesTheOriginalIntact() throws IOException {
        Path p = dir.resolve("gametime.bin");
        byte[] original = {9, 8, 7, 6};
        Files.write(p, original);
        // A non-empty directory squatting on the temporary name makes the write fail.
        Path squat = dir.resolve("gametime.bin" + FastWriter.TMP_SUFFIX);
        Files.createDirectory(squat);
        Files.write(squat.resolve("x"), new byte[1]);
        assertThrows(IOException.class, () -> FastWriter.write(p, ByteBuffer.wrap(new byte[1000])));
        assertArrayEquals(original, Files.readAllBytes(p));
    }

    @Test
    void failureInAReadOnlyDirectoryLeavesTheOriginalIntact() throws IOException {
        Path sub = Files.createDirectory(dir.resolve("ro"));
        Path p = sub.resolve("map_t.bin");
        byte[] original = {1, 1, 2, 3, 5, 8};
        Files.write(p, original);
        Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThrows(IOException.class, () -> FastWriter.write(p, ByteBuffer.wrap(new byte[50])));
            assertArrayEquals(original, Files.readAllBytes(p));
            assertFalse(Files.exists(sub.resolve("map_t.bin" + FastWriter.TMP_SUFFIX)));
        } finally {
            Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void missingDirectoryFailsWithoutCreatingAnything() {
        Path p = dir.resolve("nope").resolve("x.bin");
        assertThrows(IOException.class, () -> FastWriter.write(p, ByteBuffer.wrap(new byte[5])));
        assertFalse(Files.exists(dir.resolve("nope")));
    }
}
