package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.DirtyCells;

/**
 * Remembers the loaded area (tile rectangle) of each chunk map, as seen at the end of
 * {@code IsoChunkMap.update()}. When an area moves, both the old and the new rectangle are
 * marked: the old one may hold changes made while it was loaded. At each save the current
 * rectangles are marked as well, because the loaded area keeps changing while the player stays.
 * Only the main thread calls in (chunk map updates and saves both run there).
 */
final class AreaTracker {
    /** Extra tiles around the loaded area marked for map_meta.bin: covers rooms and buildings near the area whose record lives in a neighbouring cell. */
    static final int META_MARGIN = 256;

    /** A loaded area is never this large (RealUSA's widest view distance is a few cells); beyond it the bounds are garbage. */
    static final int AREA_MAX_CELLS = 4096;
    private static final int MAX_MAPS = 8;
    private final Object[] maps = new Object[MAX_MAPS];
    private final int[] x1 = new int[MAX_MAPS];
    private final int[] y1 = new int[MAX_MAPS];
    private final int[] x2 = new int[MAX_MAPS];
    private final int[] y2 = new int[MAX_MAPS];
    private int count;

    /**
     * Records the area of {@code map} (inclusive tile bounds); if it changed, marks the previous
     * and the new area into the given sets (either may be null).
     */
    void update(Object map, int minX, int minY, int maxX, int maxY, DirtyCells meta, DirtyCells zoneArea) {
        int k = indexOf(map);
        if (k < 0) {
            if (count == MAX_MAPS) {
                // Unexpected number of chunk maps: forget the oldest slot (it is marked first).
                mark(0, meta, zoneArea);
                System.arraycopy(maps, 1, maps, 0, MAX_MAPS - 1);
                System.arraycopy(x1, 1, x1, 0, MAX_MAPS - 1);
                System.arraycopy(y1, 1, y1, 0, MAX_MAPS - 1);
                System.arraycopy(x2, 1, x2, 0, MAX_MAPS - 1);
                System.arraycopy(y2, 1, y2, 0, MAX_MAPS - 1);
                count--;
            }
            k = count++;
            maps[k] = map;
        } else if (x1[k] == minX && y1[k] == minY && x2[k] == maxX && y2[k] == maxY) {
            return;
        } else {
            mark(k, meta, zoneArea);
        }
        x1[k] = minX;
        y1[k] = minY;
        x2[k] = maxX;
        y2[k] = maxY;
        mark(k, meta, zoneArea);
    }

    /** Marks every remembered area (called at the start of each save). */
    void markAll(DirtyCells meta, DirtyCells zoneArea) {
        for (int k = 0; k < count; k++) {
            mark(k, meta, zoneArea);
        }
    }

    private void mark(int k, DirtyCells meta, DirtyCells zoneArea) {
        if (meta != null) {
            meta.markTileRect(x1[k] - META_MARGIN, y1[k] - META_MARGIN, x2[k] + META_MARGIN, y2[k] + META_MARGIN, AREA_MAX_CELLS);
        }
        if (zoneArea != null) {
            zoneArea.markTileRect(x1[k], y1[k], x2[k], y2[k], AREA_MAX_CELLS);
        }
    }

    private int indexOf(Object map) {
        for (int k = 0; k < count; k++) {
            if (maps[k] == map) {
                return k;
            }
        }
        return -1;
    }

    void clear() {
        java.util.Arrays.fill(maps, null);
        count = 0;
    }

    int count() {
        return count;
    }
}
