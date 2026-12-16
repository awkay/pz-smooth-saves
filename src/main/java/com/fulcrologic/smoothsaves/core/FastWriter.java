package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Replacement for {@code ChunkSaveWorker.writeBufferToDisk}: one bulk write of the buffer to
 * {@code <file>.smoothsaves.tmp}, then an atomic rename over the target. Vanilla writes the same
 * bytes one at a time through a {@code BufferedOutputStream} into the truncated target, so a crash
 * mid-write leaves a partial file; here the target is either the old or the new file. The temporary
 * file is flushed to storage before the rename.
 */
public final class FastWriter {
    private FastWriter() {
    }

    public static final String TMP_SUFFIX = ".smoothsaves.tmp";

    /**
     * Writes {@code data[position, limit)} to {@code target} atomically. On failure the temporary
     * file is removed, the target is untouched, and the exception is rethrown.
     */
    public static void write(Path target, ByteBuffer data) throws IOException {
        write(target, data, true);
    }

    /** As {@link #write(Path, ByteBuffer)}; {@code flush=false} skips the fsync before the rename. */
    public static void write(Path target, ByteBuffer data, boolean flush) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + TMP_SUFFIX);
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer src = data.duplicate();
                while (src.hasRemaining()) {
                    ch.write(src);
                }
                // Data on storage before the rename, so a power loss cannot leave an empty or partial
                // file under the real name (World Streamer thread, never the main thread).
                if (flush) {
                    ch.force(false);
                }
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort; the original exception matters
            }
            throw e;
        }
    }
}
