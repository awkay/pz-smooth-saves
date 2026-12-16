package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * One save file that the engines patch in place. Two implementations:
 * <ul>
 *   <li>{@link MappedSaveFile}: a read-write memory mapping kept for the session (macOS, the tested platform);</li>
 *   <li>{@link ChannelSaveFile}: positional writes through a channel opened only during a save
 *       (every other platform; on Windows a mapped file cannot be truncated or replaced, which
 *       would conflict with the game's own full save).</li>
 * </ul>
 * Shared invariants: the file's length is {@link #size()}; bytes in {@code [dataLength, size)}
 * are zero; nothing at or beyond {@code size} is touched; {@link #guard()} must be called before
 * each save and returns non-null (and closes) when the file is no longer the one we wrote.
 */
public interface SaveFile extends AutoCloseable {
    /** Mapped sizes and file lengths are multiples of this (covers 4 KiB and 16 KiB pages). */
    long PAGE = 64 * 1024;

    /** Number of {@link #force()} calls that flushed an open file (diagnostics and tests). */
    java.util.concurrent.atomic.AtomicLong FORCED = new java.util.concurrent.atomic.AtomicLong();

    Path path();

    boolean isOpen();

    /** The file's length (data plus zero padding). */
    long size();

    long dataLength();

    /** Null if the file may be used; otherwise the reason it may not (and the file is closed). */
    String guard();

    /** Makes room for {@code [0, needed)}, extending the file with zero padding if necessary. */
    void ensureCapacity(long needed) throws IOException;

    /** Writes {@code heapSrc[0, len)} (absolute; position untouched) at file offset {@code off}. */
    void write(long off, ByteBuffer heapSrc, int len) throws IOException;

    void writeInt(long off, int v) throws IOException;

    /** Sets the end of the real data, zeroing anything between a new, shorter end and the old one. */
    void setDataLength(long newLength) throws IOException;

    /** A read-only big-endian view or copy of {@code [0, dataLength)}. */
    ByteBuffer dataView() throws IOException;

    /** End of a save (positional files release their channel and record the file's state). */
    void finish() throws IOException;

    /** Flushes our writes to storage. Slow (fsync/msync): call it off the main thread. */
    void force() throws IOException;

    @Override
    void close();

    static long roundUp(long n) {
        return (n + PAGE - 1) / PAGE * PAGE;
    }

    /**
     * File size for {@code dataLength} bytes: data + padding, rounded up to {@link #PAGE}, but not
     * above {@code maxFileSize} (the largest file the game reads back whole) unless the data itself
     * needs more.
     */
    static long sizeFor(long dataLength, long padBytes, long maxFileSize) {
        long want = roundUp(Math.max(1, dataLength + padBytes));
        if (maxFileSize > 0 && want > maxFileSize) {
            want = Math.max(dataLength, maxFileSize);
        }
        return Math.max(want, Math.max(1, dataLength));
    }

    static Path tmpPath(Path path) {
        return path.resolveSibling(path.getFileName() + ".smoothsaves.tmp");
    }

    /**
     * Writes {@code data[0, length)} plus zero padding to {@code size} bytes into a temporary file,
     * flushes it to storage, and renames it over {@code path} (so a crash or power loss leaves
     * either the old or the new complete file). On failure the temporary file is removed.
     */
    static void writeAtomically(Path path, ByteBuffer data, int length, long size) throws IOException {
        Path tmp = tmpPath(path);
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer src = data.duplicate().position(0).limit(length);
                while (src.hasRemaining()) {
                    ch.write(src);
                }
                if (size > length) {
                    ch.write(ByteBuffer.allocate(1), size - 1);
                }
                ch.force(false);
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort
            }
            throw e;
        }
    }

    /** Creates the files of one engine: mapped or positional. */
    interface Factory {
        SaveFile create(Path path, ByteBuffer data, int length, long padBytes, long maxFileSize) throws IOException;

        String name();
    }

    Factory MAPPED = new Factory() {
        public SaveFile create(Path path, ByteBuffer data, int length, long padBytes, long maxFileSize) throws IOException {
            return MappedSaveFile.create(path, data, length, padBytes, maxFileSize);
        }

        public String name() {
            return "mapped";
        }
    };

    Factory POSITIONAL = new Factory() {
        public SaveFile create(Path path, ByteBuffer data, int length, long padBytes, long maxFileSize) throws IOException {
            return ChannelSaveFile.create(path, data, length, padBytes, maxFileSize);
        }

        public String name() {
            return "positional";
        }
    };

    /** {@code mapping=auto}: memory-mapped only on macOS (the platform this was run on); positional writes elsewhere. */
    static Factory forPlatform(String mapping, String osName) {
        return switch (mapping) {
            case "on" -> MAPPED;
            case "off" -> POSITIONAL;
            default -> osName != null && osName.toLowerCase(java.util.Locale.ROOT).startsWith("mac") ? MAPPED : POSITIONAL;
        };
    }
}
