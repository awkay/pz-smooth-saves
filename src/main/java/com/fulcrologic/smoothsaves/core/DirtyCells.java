package com.fulcrologic.smoothsaves.core;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Lock-free dirty bitset over the grid's cells ({@code index = x * gridY + y}, the order of
 * map_meta.bin). Any thread may mark; the save thread takes a snapshot that atomically clears each
 * word, so a mark is either in this snapshot or stays set for the next one (never lost).
 * Marking allocates nothing.
 */
public final class DirtyCells {
    private final int minX;
    private final int minY;
    private final int gridX;
    private final int gridY;
    private final AtomicLongArray bits;

    /** {@code minX/minY} are the grid's cell coordinates of grid index (0,0). */
    public DirtyCells(int minX, int minY, int gridX, int gridY) {
        if (gridX <= 0 || gridY <= 0) {
            throw new IllegalArgumentException("empty grid " + gridX + "x" + gridY);
        }
        this.minX = minX;
        this.minY = minY;
        this.gridX = gridX;
        this.gridY = gridY;
        this.bits = new AtomicLongArray((int) ((((long) gridX * gridY) + 63) >>> 6));
    }

    public int gridX() {
        return gridX;
    }

    public int gridY() {
        return gridY;
    }

    public int size() {
        return gridX * gridY;
    }

    public int words() {
        return bits.length();
    }

    /** Marks grid index (x, y); out-of-range is ignored. */
    public void markIndex(int x, int y) {
        if (x < 0 || y < 0 || x >= gridX || y >= gridY) {
            return;
        }
        int i = x * gridY + y;
        long bit = 1L << (i & 63);
        int w = i >>> 6;
        // Avoid the CAS when already set: the common case for repeated marks.
        long v = bits.get(w);
        while ((v & bit) == 0) {
            long witness = bits.compareAndExchange(w, v, v | bit);
            if (witness == v) {
                return;
            }
            v = witness;
        }
    }

    /** Marks the cell containing tile (tx, ty) (256 squares per cell). */
    public void markTile(int tx, int ty) {
        markIndex(Math.floorDiv(tx, 256) - minX, Math.floorDiv(ty, 256) - minY);
    }

    /** Marks every cell overlapping the inclusive tile rectangle, if it spans at most 64 cells (see below). */
    public boolean markTileRect(int x1, int y1, int x2, int y2) {
        return markTileRect(x1, y1, x2, y2, 64);
    }

    /**
     * Marks every cell overlapping the inclusive tile rectangle [x1..x2] x [y1..y2], clipped to
     * the grid. A rectangle spanning more than {@code maxCells} cells marks nothing and returns
     * false: an uninitialised or corrupt object (BuildingDef bounds default to +/-10,000,000) must
     * not mark the whole world. Returns true otherwise (including an empty or off-grid rectangle).
     */
    public boolean markTileRect(int x1, int y1, int x2, int y2, int maxCells) {
        if (x2 < x1 || y2 < y1) {
            return true;
        }
        int cx1 = Math.max(Math.floorDiv(x1, 256) - minX, 0);
        int cy1 = Math.max(Math.floorDiv(y1, 256) - minY, 0);
        int cx2 = Math.min(Math.floorDiv(x2, 256) - minX, gridX - 1);
        int cy2 = Math.min(Math.floorDiv(y2, 256) - minY, gridY - 1);
        if (cx2 < cx1 || cy2 < cy1) {
            return true;
        }
        if ((long) (cx2 - cx1 + 1) * (cy2 - cy1 + 1) > maxCells) {
            return false;
        }
        for (int cx = cx1; cx <= cx2; cx++) {
            for (int cy = cy1; cy <= cy2; cy++) {
                markIndex(cx, cy);
            }
        }
        return true;
    }

    public boolean isMarked(int x, int y) {
        int i = x * gridY + y;
        return (bits.get(i >>> 6) & (1L << (i & 63))) != 0;
    }

    /**
     * Atomically moves all marks into {@code into} (length {@link #words()}), clearing this set.
     * Returns the number of marked cells.
     */
    public int snapshotAndClear(long[] into) {
        int count = 0;
        for (int w = 0; w < into.length; w++) {
            long v = bits.get(w) == 0 ? 0 : bits.getAndSet(w, 0);
            into[w] = v;
            count += Long.bitCount(v);
        }
        return count;
    }

    /** Iterates the set bits of a snapshot: returns the next set index at or after {@code from}, or -1. */
    public static int nextSet(long[] snap, int from) {
        int w = from >>> 6;
        if (w >= snap.length) {
            return -1;
        }
        long word = snap[w] & (-1L << (from & 63));
        while (true) {
            if (word != 0) {
                return (w << 6) + Long.numberOfTrailingZeros(word);
            }
            if (++w == snap.length) {
                return -1;
            }
            word = snap[w];
        }
    }

    public static boolean isSet(long[] snap, int i) {
        return i >= 0 && (i >>> 6) < snap.length && (snap[i >>> 6] & (1L << (i & 63))) != 0;
    }
}
