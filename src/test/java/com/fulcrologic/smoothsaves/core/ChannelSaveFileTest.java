package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Positional-write save files (the non-macOS default): same invariants as the mapping, nothing
 * held open between saves, and a guard on file key, exact length and modification time.
 */
class ChannelSaveFileTest {
    @TempDir
    Path dir;

    static ByteBuffer random(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return ByteBuffer.wrap(b);
    }

    @Test
    void createWritesDataAndZeroPaddingAndHoldsNothingOpen() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ByteBuffer data = random(100_003, 1);
        ChannelSaveFile f = ChannelSaveFile.create(p, data, 100_003, 50_000, 0);
        assertEquals(0, f.size() % SaveFile.PAGE);
        assertEquals(f.size(), Files.size(p));
        byte[] all = Files.readAllBytes(p);
        assertArrayEquals(data.array(), Arrays.copyOf(all, 100_003));
        for (int i = 100_003; i < all.length; i++) {
            assertEquals(0, all[i]);
        }
        assertFalse(f.channelHeld());
        assertNull(f.guard());
        assertFalse(Files.exists(SaveFile.tmpPath(p)));
    }

    @Test
    void writesGrowthAndShrinkKeepTheInvariantsAndOurOwnWritesDoNotTripTheGuard() throws IOException {
        Path p = dir.resolve("f.bin");
        ChannelSaveFile f = ChannelSaveFile.create(p, random(10_000, 2), 10_000, 1000, 0);
        for (int save = 0; save < 50; save++) {
            assertNull(f.guard(), "save " + save);
            byte[] chunk = new byte[300];
            Arrays.fill(chunk, (byte) (save + 1));
            f.write(save * 37L, ByteBuffer.wrap(chunk), 300);
            long end = 10_000 + save * 1000L;
            f.ensureCapacity(end);
            f.setDataLength(end);
            f.writeInt(end - 4, save);
            assertTrue(f.channelHeld(), "channel open during a save");
            f.finish();
            assertFalse(f.channelHeld(), "released between saves");
        }
        assertEquals(f.size(), Files.size(p));
        assertTrue(f.size() >= 10_000 + 49_000);
        f.setDataLength(5000);
        f.finish();
        byte[] all = Files.readAllBytes(p);
        for (int i = 5000; i < all.length; i++) {
            assertEquals(0, all[i], "byte " + i);
        }
        assertEquals((byte) 50, all[49 * 37]);
        assertEquals(5000, f.dataView().limit());
        assertThrows(IndexOutOfBoundsException.class, () -> f.write(f.size() - 1, ByteBuffer.wrap(new byte[2]), 2));
    }

    @Test
    void externalTruncateAndRewriteIsDetected() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ChannelSaveFile f = ChannelSaveFile.create(p, random(200_000, 3), 200_000, 1 << 20, 0);
        try (FileOutputStream out = new FileOutputStream(p.toFile())) {
            out.write(random(150_000, 4).array());
        }
        String why = f.guard();
        assertNotNull(why);
        assertTrue(why.contains("length"), why);
        assertFalse(f.isOpen());
        assertThrows(IllegalStateException.class, () -> f.write(0, ByteBuffer.wrap(new byte[1]), 1));
    }

    @Test
    void anExternalWriteOfTheSameLengthIsDetectedByTheModificationTime() throws IOException {
        Path p = dir.resolve("map_zone.bin");
        ChannelSaveFile f = ChannelSaveFile.create(p, random(5000, 5), 5000, 0, 0);
        long size = f.size();
        try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
            raf.seek(10);
            raf.write(new byte[]{1, 2, 3});
        }
        // Make the change visible even on file systems with coarse timestamps.
        Files.setLastModifiedTime(p, FileTime.fromMillis(Files.getLastModifiedTime(p).toMillis() + 2000));
        assertEquals(size, Files.size(p));
        String why = f.guard();
        assertNotNull(why);
        assertTrue(why.contains("modified"), why);
    }

    @Test
    void replacementAndDeletionAreDetected() throws IOException {
        Path p = dir.resolve("map_meta.bin");
        ChannelSaveFile f = ChannelSaveFile.create(p, random(5000, 6), 5000, 1000, 0);
        Path other = dir.resolve("other.bin");
        Files.write(other, new byte[(int) f.size()]);
        Files.setLastModifiedTime(other, Files.getLastModifiedTime(p));
        Files.move(other, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        assertNotNull(f.guard(), "a different inode (macOS/Linux file key)");
        ChannelSaveFile g = ChannelSaveFile.create(p, random(5000, 7), 5000, 1000, 0);
        Files.delete(p);
        assertEquals("file missing", g.guard());
    }

    @Test
    void platformSelection() {
        assertSame(SaveFile.MAPPED, SaveFile.forPlatform("auto", "Mac OS X"));
        assertSame(SaveFile.POSITIONAL, SaveFile.forPlatform("auto", "Windows 11"));
        assertSame(SaveFile.POSITIONAL, SaveFile.forPlatform("auto", "Linux"));
        assertSame(SaveFile.POSITIONAL, SaveFile.forPlatform("auto", null));
        assertSame(SaveFile.MAPPED, SaveFile.forPlatform("on", "Windows 11"));
        assertSame(SaveFile.POSITIONAL, SaveFile.forPlatform("off", "Mac OS X"));
    }
}
