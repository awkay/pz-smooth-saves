package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Objects;

/**
 * A save file patched with positional writes. The channel is opened at the first write of a
 * save and closed by {@link #finish()}, so between saves Smooth Saves holds nothing open: the
 * game's own full save can truncate or replace the file on any platform (on Windows a mapped or
 * open-without-share file could not be).
 *
 * <p>The guard compares the file key (when the platform has one; Windows returns null), the exact
 * length, and the last-modified time recorded after our own last write. Any write by someone else
 * changes the length or the modification time; a replacement changes the key (or, without keys,
 * the time). The time check is the third layer, after the full-save hook and the length check.
 * Blind spot: an external write of exactly our length within the file system's timestamp update
 * granularity of our last write. That is not the stored resolution (NTFS 100 ns units, APFS 1 ns);
 * APFS gave distinct times 26 µs apart in a probe; NTFS/ext4 update granularity is unverified
 * (likely milliseconds).
 */
public final class ChannelSaveFile implements SaveFile {
    private final Path path;
    private final long padBytes;
    private final long maxFileSize;
    private FileChannel ch;
    private boolean open;
    private long size;
    private long dataLength;
    private Object fileKey;
    private FileTime modified;
    private boolean dirty;

    private ChannelSaveFile(Path path, long padBytes, long maxFileSize) {
        this.path = path;
        this.padBytes = padBytes;
        this.maxFileSize = maxFileSize;
    }

    public static ChannelSaveFile create(Path path, ByteBuffer data, int length, long padBytes, long maxFileSize) throws IOException {
        ChannelSaveFile f = new ChannelSaveFile(path, padBytes, maxFileSize);
        long size = SaveFile.sizeFor(length, padBytes, maxFileSize);
        SaveFile.writeAtomically(path, data, length, size);
        f.size = size;
        f.dataLength = length;
        f.open = true;
        f.record();
        if (f.size != size) {
            f.close();
            throw new IOException("wrote " + size + " bytes but " + path + " is " + f.size);
        }
        return f;
    }

    private void record() throws IOException {
        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
        fileKey = a.fileKey();
        modified = a.lastModifiedTime();
        size = a.size();
    }

    @Override
    public Path path() {
        return path;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    public long dataLength() {
        return dataLength;
    }

    @Override
    public String guard() {
        if (!open) {
            return "file closed";
        }
        try {
            BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
            String why = null;
            if (fileKey != null && !Objects.equals(a.fileKey(), fileKey)) {
                why = "file replaced (file key " + fileKey + " -> " + a.fileKey() + ")";
            } else if (a.size() != size) {
                why = "file length changed (" + size + " -> " + a.size() + ")";
            } else if (!a.lastModifiedTime().equals(modified)) {
                why = "file modified by someone else (" + modified + " -> " + a.lastModifiedTime() + ")";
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

    private FileChannel channel() throws IOException {
        if (!open) {
            throw new IllegalStateException(path + " is closed");
        }
        if (ch == null) {
            ch = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
        }
        dirty = true;
        return ch;
    }

    private void writeFully(long off, ByteBuffer src) throws IOException {
        FileChannel c = channel();
        long p = off;
        while (src.hasRemaining()) {
            p += c.write(src, p);
        }
    }

    private void requireRange(long off, long len) {
        if (off < 0 || len < 0 || off + len > size) {
            throw new IndexOutOfBoundsException("[" + off + ", " + (off + len) + ") outside file of " + size + " bytes");
        }
    }

    @Override
    public void ensureCapacity(long needed) throws IOException {
        if (!open) {
            throw new IllegalStateException(path + " is closed");
        }
        if (needed <= size) {
            return;
        }
        long grownPad = Math.max(padBytes, size / 2);
        long newSize = Math.max(SaveFile.sizeFor(needed, grownPad, maxFileSize), needed);
        writeFully(newSize - 1, ByteBuffer.allocate(1));
        size = newSize;
    }

    @Override
    public void write(long off, ByteBuffer heapSrc, int len) throws IOException {
        requireRange(off, len);
        writeFully(off, ByteBuffer.wrap(heapSrc.array(), heapSrc.arrayOffset(), len));
    }

    @Override
    public void writeInt(long off, int v) throws IOException {
        requireRange(off, 4);
        writeFully(off, ByteBuffer.allocate(4).putInt(0, v));
    }

    @Override
    public void setDataLength(long newLength) throws IOException {
        if (newLength > size) {
            throw new IllegalStateException("data length " + newLength + " beyond file size " + size);
        }
        if (newLength < dataLength) {
            writeFully(newLength, ByteBuffer.allocate((int) (dataLength - newLength)));
        }
        dataLength = newLength;
    }

    @Override
    public ByteBuffer dataView() throws IOException {
        if (!open) {
            throw new IllegalStateException(path + " is closed");
        }
        ByteBuffer b = ByteBuffer.allocate((int) dataLength);
        try (FileChannel r = FileChannel.open(path, StandardOpenOption.READ)) {
            long p = 0;
            while (b.hasRemaining()) {
                int n = r.read(b, p);
                if (n < 0) {
                    throw new IOException("short read of " + path);
                }
                p += n;
            }
        }
        return b.flip().asReadOnlyBuffer();
    }

    @Override
    public void finish() throws IOException {
        if (ch != null) {
            FileChannel c = ch;
            ch = null;
            c.close();
        }
        if (open && dirty) {
            dirty = false;
            record();
        }
    }

    @Override
    public void force() throws IOException {
        if (!open) {
            return;
        }
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.WRITE)) {
            c.force(false);
        }
        FORCED.incrementAndGet();
    }

    /** Tests: whether a channel is held right now (it must not be between saves). */
    boolean channelHeld() {
        return ch != null;
    }

    @Override
    public void close() {
        open = false;
        if (ch != null) {
            try {
                ch.close();
            } catch (IOException ignored) {
                // nothing to do
            }
            ch = null;
        }
    }
}
