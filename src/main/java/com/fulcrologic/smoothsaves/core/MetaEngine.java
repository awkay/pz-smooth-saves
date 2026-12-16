package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;

/**
 * Incremental writer of map_meta.bin through a {@link SaveFile} (memory-mapped or positional).
 *
 * <p>First save (and after any guard trip or structure change): full write of our own
 * serialization, verified byte-for-byte against the game's, recording each cell's offset. Later
 * saves: re-serialize only the dirty cells, require each to keep its length, copy them in place,
 * and regenerate part 1 at the end. Single-threaded (the save thread); only {@link #dirty()} is
 * shared with marking threads.
 */
public final class MetaEngine {
    public enum Kind { INCREMENTAL, FULL, DISABLED }

    /** What one save did. */
    public static final class Result {
        public Kind kind;
        public String fullReason;
        public int cellsWritten;
        public long bytesWritten;
        public long nanos;
        public String check;
        public long checkNanos;
        public List<MetaFormat.CellDiff> checkDiffs = List.of();
        public int dataLength;
        /** Full writes: how many serializations it took for ours and the game's to agree (1 normally). */
        public int selfCheckAttempts;
        /** Check mode found a difference and the healing full write did not happen: the file is known to be wrong. */
        public boolean healFailed;

        @Override
        public String toString() {
            return kind + (fullReason != null ? "(" + fullReason + ")" : "") + " cells=" + cellsWritten
                    + " bytes=" + bytesWritten + (check != null ? " check=" + check : "");
        }
    }

    private final long padBytes;
    private long maxFileSize;
    private final Scratch scratch;
    private final GrowableBuffer cell = new GrowableBuffer(64 * 1024);
    private final GrowableBuffer tail = new GrowableBuffer(64 * 1024);

    private volatile DirtyCells dirty;
    private MetaFormat.Layout layout;
    private SaveFile file;
    private final SaveFile.Factory files;
    private volatile String pendingFull;
    private Path path;
    private Object identity;
    private String disabledReason;
    private long[] snapshot = new long[0];
    private long[] lastSnapshot = new long[0];

    /**
     * @param maxFileSize largest file the game reads back whole (padding is capped to stay below it); 0 = no cap
     */
    public MetaEngine(long padBytes, long maxFileSize, Scratch scratch) {
        this(padBytes, maxFileSize, scratch, SaveFile.MAPPED);
    }

    public MetaEngine(long padBytes, long maxFileSize, Scratch scratch, SaveFile.Factory files) {
        this.padBytes = padBytes;
        this.maxFileSize = maxFileSize;
        this.scratch = scratch;
        this.files = files;
    }

    /**
     * Makes the next save a full write (any thread): a change may have been missed, for example
     * because a marking hook failed.
     */
    public void requestFull(String reason) {
        pendingFull = reason;
    }

    /** The current dirty set, or null before the first full write (marks are then pointless). */
    public DirtyCells dirty() {
        return dirty;
    }

    public MetaFormat.Layout layout() {
        return layout;
    }

    public SaveFile file() {
        return file;
    }

    public String disabledReason() {
        return disabledReason;
    }

    /** Largest file the game can read back whole (padding is capped below it); 0 = no cap. Applies to the next full write or remap. */
    public void setMaxFileSize(long max) {
        this.maxFileSize = max;
    }

    public boolean isMapped(Path p) {
        return file != null && file.isOpen() && file.path().equals(p);
    }

    /** Drops the mapping and layout; the next save is a full write. */
    public void invalidate() {
        if (file != null) {
            file.close();
        }
        file = null;
        layout = null;
        identity = null;
        path = null;
        dirty = null;
    }

    /** Disables the engine for this session (the caller lets vanilla save). */
    public void disable(String reason) {
        invalidate();
        disabledReason = reason;
    }

    /** Snapshot of the cells written by the last incremental save (for check reports). */
    public boolean wasMarked(int index) {
        return DirtyCells.isSet(lastSnapshot, index);
    }

    /**
     * Saves {@code src} to {@code target}.
     *
     * @param identity object identifying the world (the IsoMetaGrid); a different one forces a full write
     * @return the result, or kind DISABLED if the engine is (or became) disabled: the caller must then let vanilla save
     */
    public Result save(MetaSource src, Path target, Object identity) throws IOException {
        Result r = new Result();
        long t0 = System.nanoTime();
        try {
            if (disabledReason != null) {
                r.kind = Kind.DISABLED;
                r.fullReason = disabledReason;
                return r;
            }
            String why = structureReason(src, target, identity);
            if (why == null) {
                why = file.guard();
            }
            if (why != null) {
                full(src, target, identity, why, r);
            } else {
                incremental(src, r);
            }
            finishFile();
            return r;
        } finally {
            r.nanos = System.nanoTime() - t0;
            r.dataLength = file != null && file.isOpen() ? (int) file.dataLength() : 0;
        }
    }

    private void finishFile() throws IOException {
        if (file != null && file.isOpen()) {
            file.finish();
        }
    }

    private String structureReason(MetaSource src, Path target, Object id) {
        if (layout == null || file == null) {
            return "first save";
        }
        String forced = pendingFull;
        if (forced != null) {
            return forced;
        }
        if (id != identity) {
            return "different world";
        }
        if (!target.equals(path)) {
            return "save path changed";
        }
        if (src.minX() != layout.minX() || src.minY() != layout.minY() || src.maxX() != layout.maxX()
                || src.maxY() != layout.maxY()) {
            return "grid bounds changed";
        }
        if (src.gridX() != layout.gridX() || src.gridY() != layout.gridY()) {
            return "grid size changed";
        }
        return null;
    }

    private void incremental(MetaSource src, Result r) throws IOException {
        DirtyCells d = dirty;
        if (snapshot.length != d.words()) {
            snapshot = new long[d.words()];
            lastSnapshot = new long[d.words()];
        }
        d.snapshotAndClear(snapshot);
        long[] swap = lastSnapshot;
        lastSnapshot = snapshot;
        snapshot = swap;
        long[] snap = lastSnapshot;
        int gy = layout.gridY();
        int[] off = layout.cellOffset();
        for (int i = DirtyCells.nextSet(snap, 0); i >= 0; i = DirtyCells.nextSet(snap, i + 1)) {
            if (i >= layout.cells()) {
                break;
            }
            int x = i / gy;
            int y = i % gy;
            ByteBuffer b = cell.fill(buf -> src.writeCell(x, y, buf));
            int len = b.position();
            int expected = off[i + 1] - off[i];
            if (len != expected) {
                full(src, path, identity, "cell grid(" + x + "," + y + ") world(" + (layout.minX() + x) + ","
                        + (layout.minY() + y) + ") length " + expected + " -> " + len, r);
                return;
            }
            file.write(off[i], b, len);
            r.cellsWritten++;
            r.bytesWritten += len;
        }
        ByteBuffer t = tail.fill(src::writePart1);
        int tlen = t.position();
        long end = (long) layout.part0End() + tlen;
        if (maxFileSize > 0 && end > maxFileSize) {
            full(src, path, identity, "data would exceed the game's read buffer", r);
            return;
        }
        file.ensureCapacity(end);
        file.write(layout.part0End(), t, tlen);
        file.setDataLength(end);
        r.bytesWritten += tlen;
        r.kind = Kind.INCREMENTAL;
    }

    private void full(MetaSource src, Path target, Object id, String reason, Result r) throws IOException {
        invalidate();
        pendingFull = null;
        // Arm a fresh dirty set before reading the world: anything changed while we serialize is
        // marked and rewritten by the next save.
        DirtyCells d = new DirtyCells(src.minX(), src.minY(), src.gridX(), src.gridY());
        dirty = d;

        int gx = src.gridX();
        int gy = src.gridY();
        if (gx != src.maxX() - src.minX() + 1 || gy != src.maxY() - src.minY() + 1) {
            disable("grid " + gx + "x" + gy + " does not match bounds " + src.minX() + "," + src.minY() + ".."
                    + src.maxX() + "," + src.maxY());
            r.kind = Kind.DISABLED;
            r.fullReason = disabledReason;
            return;
        }
        int[] offsets = new int[gx * gy + 1];
        ByteBuffer o = null;
        int len = 0;
        int version = 0;
        // Two attempts: a mismatch caused by another thread changing a flag between the two
        // serializations is not repeatable; a real format difference is.
        for (int attempt = 1; ; attempt++) {
            ByteBuffer ref = scratch.reference().fill(src::writeVanilla);
            int refLen = ref.position();
            int ver = MetaFormat.readVersion(ref);
            GrowableBuffer ours = scratch.ours();
            ours.ensureCapacity(refLen + 64);
            o = ours.fill(buf -> MetaFormat.writeFull(src, ver, buf, offsets));
            len = o.position();
            MetaFormat.Comparison cmp = MetaFormat.compare(o, len, ref, refLen);
            if (cmp.identical()) {
                version = ver;
                r.selfCheckAttempts = attempt;
                break;
            }
            if (attempt == 2) {
                String first = cmp.cells().isEmpty() ? "" : "; first: " + cmp.cells().getFirst();
                disable("self-check failed twice: our serialization differs from the game's: " + cmp.summary() + first);
                r.kind = Kind.DISABLED;
                r.fullReason = disabledReason;
                return;
            }
        }
        if (maxFileSize > 0 && len > maxFileSize) {
            disable("map_meta.bin needs " + len + " bytes but the game reads back at most " + maxFileSize
                    + " (SliceY.SliceBuffer); the game cannot load it either way");
            r.kind = Kind.DISABLED;
            r.fullReason = disabledReason;
            return;
        }
        file = files.create(target, o, len, padBytes, maxFileSize);
        layout = new MetaFormat.Layout(version, src.minX(), src.minY(), src.maxX(), src.maxY(), offsets);
        path = target;
        identity = id;
        r.kind = Kind.FULL;
        r.fullReason = reason;
        r.cellsWritten = gx * gy;
        r.bytesWritten = len;
    }

    /**
     * Check mode: serializes the world the game's way and compares it with the mapped file. On a
     * difference, rewrites the file in full (self-heal). Call right after an incremental save.
     */
    public void check(MetaSource src, Result r) throws IOException {
        long t0 = System.nanoTime();
        try {
            if (file == null || !file.isOpen() || layout == null) {
                r.check = "skipped";
                return;
            }
            ByteBuffer ref = scratch.reference().fill(src::writeVanilla);
            int refLen = ref.position();
            ByteBuffer mapped = file.dataView();
            MetaFormat.Comparison cmp = MetaFormat.compare(mapped, mapped.limit(), ref, refLen);
            if (cmp.identical()) {
                r.check = "ok";
                return;
            }
            r.checkDiffs = cmp.cells();
            r.check = "DIFF(" + cmp.summary() + ")";
            Result healed = new Result();
            try {
                full(src, path, identity, "check mismatch", healed);
                finishFile();
            } catch (IOException | RuntimeException e) {
                invalidate();
                healed.kind = null;
                healed.fullReason = e.toString();
            }
            if (healed.kind == Kind.FULL) {
                r.check += " healed by full write";
            } else {
                r.healFailed = true;
                r.check += " heal failed: " + healed.fullReason;
            }
        } finally {
            r.checkNanos = System.nanoTime() - t0;
        }
    }

}
