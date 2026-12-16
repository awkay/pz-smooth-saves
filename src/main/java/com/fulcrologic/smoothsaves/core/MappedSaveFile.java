package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/**
 * One read-write memory mapping of one save file (map_meta.bin or map_zone.bin).
 *
 * <p>Invariants while open:
 * <ul>
 *   <li>The file's length equals {@link #mappedSize()}: we map the whole file and never truncate it.</li>
 *   <li>Bytes in {@code [dataLength, mappedSize)} are zero (trailing padding the game's loaders ignore).</li>
 *   <li>No access touches an address at or beyond {@code mappedSize}; every write is bounds-checked.</li>
 * </ul>
 * Before each use the owner calls {@link #guard()}: if the file was replaced (different file key),
 * truncated or extended by someone else (length differs from {@code mappedSize}), or deleted, the
 * mapping is closed and the caller must rewrite the file in full. That is the defence against the
 * game's own full save, which truncates the file and rewrites it through a {@code FileOutputStream}.
 *
 * <p>The mapping lives in a shared {@link Arena}; {@link #close()} unmaps deterministically. Any
 * access after close throws {@link IllegalStateException} (it cannot touch unmapped memory).
 */
public final class MappedSaveFile implements SaveFile {

    private final Path path;
    private Arena arena;
    private MemorySegment seg;
    private Object fileKey;
    private long mappedSize;
    private long dataLength;
    private final long padBytes;
    private final long maxFileSize;
    private int remaps;

    private MappedSaveFile(Path path, long padBytes, long maxFileSize) {
        this.path = path;
        this.padBytes = padBytes;
        this.maxFileSize = maxFileSize;
    }

    public static long roundUp(long n) {
        return SaveFile.roundUp(n);
    }

    static long sizeFor(long dataLength, long padBytes, long maxFileSize) {
        return SaveFile.sizeFor(dataLength, padBytes, maxFileSize);
    }

    static Path tmpPath(Path path) {
        return SaveFile.tmpPath(path);
    }

    /**
     * Writes {@code data[0, length)} plus zero padding to {@code path} atomically (temporary file,
     * flushed, then renamed over the target) and maps the result.
     *
     * @param maxFileSize 0 for no limit
     */
    public static MappedSaveFile create(Path path, ByteBuffer data, int length, long padBytes, long maxFileSize) throws IOException {
        MappedSaveFile f = new MappedSaveFile(path, padBytes, maxFileSize);
        long size = sizeFor(length, padBytes, maxFileSize);
        SaveFile.writeAtomically(path, data, length, size);
        f.map(size);
        f.dataLength = length;
        return f;
    }

    private void map(long size) throws IOException {
        Arena a = Arena.ofShared();
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            MemorySegment s = ch.map(FileChannel.MapMode.READ_WRITE, 0, size, a);
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            if (attrs.size() != size) {
                a.close();
                throw new IOException("mapped " + size + " bytes but " + path + " is " + attrs.size());
            }
            this.arena = a;
            this.seg = s;
            this.mappedSize = size;
            this.fileKey = attrs.fileKey();
        } catch (IOException | RuntimeException e) {
            if (a.scope().isAlive()) {
                a.close();
            }
            throw e;
        }
    }

    @Override
    public Path path() {
        return path;
    }

    @Override
    public boolean isOpen() {
        return seg != null;
    }

    public long mappedSize() {
        return mappedSize;
    }

    @Override
    public long size() {
        return mappedSize;
    }

    /** Nothing to release between saves: the mapping lives for the session. */
    @Override
    public void finish() {
    }

    /** msync of the mapping (dirty pages to storage). */
    @Override
    public void force() {
        if (seg != null) {
            seg.force();
            FORCED.incrementAndGet();
        }
    }

    @Override
    public void writeInt(long off, int v) {
        requireRange(off, 4);
        seg.set(ValueLayout.JAVA_INT_UNALIGNED.withOrder(java.nio.ByteOrder.BIG_ENDIAN), off, v);
    }

    @Override
    public long dataLength() {
        return dataLength;
    }

    public int remaps() {
        return remaps;
    }

    /**
     * Checks the file is still the one we mapped and has the length we gave it. On any mismatch
     * (or if the file is gone, or already closed) closes the mapping and returns a reason; returns
     * null when the mapping may be used.
     */
    @Override
    public String guard() {
        if (seg == null) {
            return "mapping closed";
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            String why = null;
            if (!Objects.equals(attrs.fileKey(), fileKey)) {
                why = "file replaced (file key " + fileKey + " -> " + attrs.fileKey() + ")";
            } else if (attrs.size() != mappedSize) {
                why = "file length changed (" + mappedSize + " -> " + attrs.size() + ")";
            }
            if (why != null) {
                close();
            }
            return why;
        } catch (NoSuchFileException e) {
            close();
            return "file missing";
        } catch (IOException e) {
            close();
            return "cannot stat file: " + e;
        }
    }

    /** Makes sure {@code [0, needed)} is mapped, remapping larger (with geometric padding) if not. */
    @Override
    public void ensureCapacity(long needed) throws IOException {
        requireOpen();
        if (needed <= mappedSize) {
            return;
        }
        long grownPad = Math.max(padBytes, mappedSize / 2);
        long size = Math.max(sizeFor(needed, grownPad, maxFileSize), needed);
        // Re-check the file before extending it: never extend a file someone else rewrote.
        String why = guard();
        if (why != null) {
            throw new IOException("cannot grow mapping: " + why);
        }
        closeMappingOnly();
        map(size);
        remaps++;
    }

    /** Copies {@code src[srcOff, srcOff+len)} to file offset {@code off}. */
    public void write(long off, byte[] src, int srcOff, int len) {
        requireRange(off, len);
        MemorySegment.copy(src, srcOff, seg, ValueLayout.JAVA_BYTE, off, len);
    }

    /** Copies the heap buffer's bytes {@code [0, len)} (absolute; position untouched) to file offset {@code off}. */
    @Override
    public void write(long off, ByteBuffer heapSrc, int len) {
        if (!heapSrc.hasArray()) {
            throw new IllegalArgumentException("heap buffer required");
        }
        write(off, heapSrc.array(), heapSrc.arrayOffset(), len);
    }

    public void fillZero(long off, long len) {
        if (len <= 0) {
            return;
        }
        requireRange(off, len);
        seg.asSlice(off, len).fill((byte) 0);
    }

    /**
     * Sets the end of the real data. Bytes between the new end and the old end are zeroed so the
     * padding invariant holds.
     */
    @Override
    public void setDataLength(long newLength) {
        requireOpen();
        if (newLength > mappedSize) {
            throw new IllegalStateException("data length " + newLength + " beyond mapping " + mappedSize);
        }
        if (newLength < dataLength) {
            fillZero(newLength, dataLength - newLength);
        }
        dataLength = newLength;
    }

    /** Copies {@code [off, off+len)} of the mapping into {@code dst} starting at {@code dstOff}. */
    public void read(long off, byte[] dst, int dstOff, int len) {
        requireRange(off, len);
        MemorySegment.copy(seg, ValueLayout.JAVA_BYTE, off, dst, dstOff, len);
    }

    public byte readByte(long off) {
        requireRange(off, 1);
        return seg.get(ValueLayout.JAVA_BYTE, off);
    }

    /** A read-only big-endian view of {@code [0, dataLength)}; invalid after close/remap. */
    @Override
    public ByteBuffer dataView() {
        requireOpen();
        return seg.asSlice(0, dataLength).asByteBuffer().asReadOnlyBuffer();
    }

    /** Returns true if every byte in {@code [from, mappedSize)} is zero. */
    public boolean tailIsZero(long from) {
        requireOpen();
        for (long i = from; i < mappedSize; i++) {
            if (seg.get(ValueLayout.JAVA_BYTE, i) != 0) {
                return false;
            }
        }
        return true;
    }

    private void requireOpen() {
        if (seg == null) {
            throw new IllegalStateException("mapping of " + path + " is closed");
        }
    }

    private void requireRange(long off, long len) {
        requireOpen();
        if (off < 0 || len < 0 || off + len > mappedSize) {
            throw new IndexOutOfBoundsException("[" + off + ", " + (off + len) + ") outside mapping of " + mappedSize + " bytes");
        }
    }

    private void closeMappingOnly() {
        Arena a = arena;
        arena = null;
        seg = null;
        if (a != null && a.scope().isAlive()) {
            a.close();
        }
    }

    /** Unmaps. Idempotent. The file itself is left as it is (data plus zero padding). */
    @Override
    public void close() {
        closeMappingOnly();
        fileKey = null;
    }

    /** True if this arena is alive (for tests: closed mappings release their memory). */
    public boolean arenaAlive() {
        return arena != null && arena.scope().isAlive();
    }
}
