package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Spec test 6: mapping lifecycle, padding, growth, external truncation/replacement, release. */
class MappedSaveFileTest {
    @TempDir
    Path dir;

    static ByteBuffer random(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return ByteBuffer.wrap(b);
    }

    static byte[] fileBytes(Path p) throws IOException {
        return Files.readAllBytes(p);
    }

    @Test
    void createWritesDataThenZeroPaddingToAPageMultiple() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ByteBuffer data = random(100_003, 1);
        try (MappedSaveFile f = MappedSaveFile.create(p, data, 100_003, 50_000, 0)) {
            assertEquals(0, f.mappedSize() % MappedSaveFile.PAGE);
            assertTrue(f.mappedSize() >= 150_003);
            assertEquals(f.mappedSize(), Files.size(p));
            assertEquals(100_003, f.dataLength());
            byte[] all = fileBytes(p);
            assertArrayEquals(data.array(), Arrays.copyOf(all, 100_003));
            for (int i = 100_003; i < all.length; i++) {
                assertEquals(0, all[i], "padding byte " + i);
            }
            assertTrue(f.tailIsZero(f.dataLength()));
            assertNull(f.guard());
            assertFalse(Files.exists(MappedSaveFile.tmpPath(p)), "temporary file removed");
        }
    }

    @Test
    void sizeCapKeepsPaddingBelowTheGamesReadLimitButNeverCutsData() {
        assertEquals(MappedSaveFile.roundUp(1000 + 4096), MappedSaveFile.sizeFor(1000, 4096, 0));
        assertEquals(2000, MappedSaveFile.sizeFor(1000, 1 << 20, 2000));
        assertEquals(5000, MappedSaveFile.sizeFor(5000, 1 << 20, 2000), "data larger than the cap is still fully mapped");
    }

    @Test
    void growthWithinPaddingDoesNotRemapAndShrinkZeroesTheOldTail() throws IOException {
        Path p = dir.resolve("f.bin");
        ByteBuffer data = random(10_000, 2);
        try (MappedSaveFile f = MappedSaveFile.create(p, data, 10_000, 100_000, 0)) {
            long size = f.mappedSize();
            byte[] extra = new byte[5_000];
            Arrays.fill(extra, (byte) 7);
            f.ensureCapacity(15_000);
            assertEquals(0, f.remaps());
            f.write(10_000, extra, 0, extra.length);
            f.setDataLength(15_000);
            assertEquals(size, Files.size(p));
            // shrink: [9000, 15000) must become zero
            f.setDataLength(9_000);
            assertTrue(f.tailIsZero(9_000));
            byte[] all = fileBytes(p);
            assertArrayEquals(Arrays.copyOf(data.array(), 9_000), Arrays.copyOf(all, 9_000));
            assertNull(f.guard());
        }
    }

    @Test
    void growthBeyondTheMappingRemapsLargerKeepingDataAndZeroPadding() throws IOException {
        Path p = dir.resolve("f.bin");
        ByteBuffer data = random(70_000, 3);
        try (MappedSaveFile f = MappedSaveFile.create(p, data, 70_000, 1000, 0)) {
            long before = f.mappedSize();
            long need = before + 12_345;
            f.ensureCapacity(need);
            assertEquals(1, f.remaps());
            assertTrue(f.mappedSize() >= need);
            assertTrue(f.mappedSize() >= before + before / 2, "padding grows geometrically");
            assertEquals(f.mappedSize(), Files.size(p));
            byte[] tail = new byte[(int) (need - 70_000)];
            Arrays.fill(tail, (byte) 9);
            f.write(70_000, tail, 0, tail.length);
            f.setDataLength(need);
            assertTrue(f.tailIsZero(need));
            byte[] all = fileBytes(p);
            assertArrayEquals(data.array(), Arrays.copyOf(all, 70_000));
            assertNull(f.guard(), "our own remap does not trip the guard");
        }
    }

    @Test
    void writesOutsideTheMappingAreRejectedNotPerformed() throws IOException {
        Path p = dir.resolve("f.bin");
        try (MappedSaveFile f = MappedSaveFile.create(p, random(100, 4), 100, 0, 0)) {
            byte[] b = new byte[10];
            assertThrows(IndexOutOfBoundsException.class, () -> f.write(f.mappedSize() - 5, b, 0, 10));
            assertThrows(IndexOutOfBoundsException.class, () -> f.write(-1, b, 0, 1));
            assertThrows(IllegalStateException.class, () -> f.setDataLength(f.mappedSize() + 1));
        }
    }

    /** What the game's full save does: FileOutputStream on the same path (truncate, same inode), buffered writes. */
    static void vanillaRewrite(Path p, byte[] content) throws IOException {
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(p.toFile()))) {
            out.write(content);
        }
    }

    @Test
    void externalTruncateAndRewriteOfTheSameInodeIsDetectedAndNeverTouched() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ByteBuffer data = random(200_000, 5);
        MappedSaveFile f = MappedSaveFile.create(p, data, 200_000, 1 << 20, 0);
        Object keyBefore = Files.readAttributes(p, BasicFileAttributes.class).fileKey();
        // The game rewrites the file shorter than our mapping (it writes no padding).
        byte[] vanilla = random(150_000, 6).array();
        vanillaRewrite(p, vanilla);
        assertEquals(keyBefore, Files.readAttributes(p, BasicFileAttributes.class).fileKey(), "same inode");
        String why = f.guard();
        assertNotNull(why);
        assertTrue(why.contains("length"), why);
        assertFalse(f.isOpen(), "guard closed the mapping");
        assertFalse(f.arenaAlive());
        byte[] b = new byte[16];
        // Any use after the trip is an exception, never an access to unmapped or truncated memory.
        assertThrows(IllegalStateException.class, () -> f.write(0, b, 0, 16));
        assertThrows(IllegalStateException.class, () -> f.write(199_000, b, 0, 16));
        assertThrows(IllegalStateException.class, f::dataView);
        assertThrows(IllegalStateException.class, () -> f.ensureCapacity(10));
        assertArrayEquals(vanilla, fileBytes(p), "the game's file is untouched");
    }

    @Test
    void externalRewriteLongerThanTheMappingIsAlsoDetected() throws IOException {
        Path p = dir.resolve("map_zone.bin");
        MappedSaveFile f = MappedSaveFile.create(p, random(1000, 7), 1000, 0, 0);
        vanillaRewrite(p, random((int) f.mappedSize() + 1, 8).array());
        assertNotNull(f.guard());
        assertFalse(f.isOpen());
    }

    @Test
    void replacementByRenameIsDetected() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        MappedSaveFile f = MappedSaveFile.create(p, random(5000, 9), 5000, 1000, 0);
        long size = f.mappedSize();
        // A new file of exactly the same length, renamed over ours: only the file key differs.
        Path other = dir.resolve("other.bin");
        Files.write(other, new byte[(int) size]);
        Files.move(other, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        String why = f.guard();
        assertNotNull(why);
        assertTrue(why.contains("replaced"), why);
        assertFalse(f.isOpen());
    }

    @Test
    void deletedFileIsDetected() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        MappedSaveFile f = MappedSaveFile.create(p, random(5000, 10), 5000, 0, 0);
        Files.delete(p);
        assertEquals("file missing", f.guard());
        assertFalse(f.isOpen());
    }

    @Test
    void closedMappingsAreReleasedAndTheFileStaysValid() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ByteBuffer data = random(1 << 20, 11);
        for (int i = 0; i < 300; i++) {
            MappedSaveFile f = MappedSaveFile.create(p, data, data.capacity(), 1 << 20, 0);
            assertTrue(f.arenaAlive());
            f.write(i, new byte[]{(byte) i}, 0, 1);
            f.close();
            assertFalse(f.arenaAlive());
            assertFalse(f.isOpen());
            f.close(); // idempotent
            assertThrows(IllegalStateException.class, () -> f.readByte(0));
            assertEquals((byte) i, fileBytes(p)[i], "write through the mapping reached the file");
        }
        // 300 cycles of 2 MiB mappings: with leaks this would hold 600 MiB of address space and file handles.
        Files.delete(p);
        assertFalse(Files.exists(p));
    }

    @Test
    void writesAreVisibleThroughOrdinaryReads() throws IOException {
        Path p = dir.resolve("f.bin");
        try (MappedSaveFile f = MappedSaveFile.create(p, random(4096, 12), 4096, 4096, 0)) {
            f.write(100, new byte[]{1, 2, 3}, 0, 3);
            f.writeInt(200, 0x01020304);
            byte[] all = fileBytes(p);
            assertEquals(1, all[100]);
            assertEquals(3, all[102]);
            assertEquals(ByteBuffer.wrap(all).getInt(200), 0x01020304, "big-endian like the game");
            ByteBuffer view = f.dataView();
            assertEquals(4096, view.limit());
            assertEquals(0x01020304, view.getInt(200));
        }
    }

    /**
     * Informational: what happens if code DID touch a mapping after an external truncation (the
     * case the guard exists to prevent). Runs in a child JVM so a crash cannot take down the test
     * run. The result is printed for the test report; the test passes either way, but the guard
     * tests above must make this path unreachable.
     */
    @Test
    void unguardedAccessAfterTruncationInAChildJvmIsReported() throws Exception {
        Path p = dir.resolve("victim.bin");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process proc = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                TruncationVictim.class.getName(), p.toString())
                .redirectErrorStream(true).start();
        boolean done = proc.waitFor(60, TimeUnit.SECONDS);
        String out = new String(proc.getInputStream().readAllBytes());
        if (!done) {
            proc.destroyForcibly();
        }
        String last = out.lines().filter(l -> l.startsWith("RESULT") || l.contains("SIGBUS") || l.contains("fatal error"))
                .findFirst().orElse(out.lines().reduce((a, b) -> b).orElse(""));
        System.out.println("[sigbus experiment] exit=" + (done ? proc.exitValue() : "timeout") + " " + last);
        assertNotEquals("", out);
    }

    /** Child process for the experiment above. */
    public static final class TruncationVictim {
        public static void main(String[] args) throws Exception {
            Path p = Path.of(args[0]);
            MappedSaveFile f = MappedSaveFile.create(p, ByteBuffer.allocate(1 << 20), 1 << 20, 1 << 20, 0);
            new FileOutputStream(p.toFile()).close(); // truncate to 0, same inode
            try {
                // Bypass the guard deliberately: write into the now-unbacked mapping.
                f.write(1 << 19, new byte[4096], 0, 4096);
                System.out.println("RESULT no fault (write into truncated region did not fault)");
            } catch (Throwable t) {
                System.out.println("RESULT exception " + t);
            }
        }
    }
}
