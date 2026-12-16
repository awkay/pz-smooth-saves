package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** Spec test 8: DirtyCells, DirtySet and IdentityIntMap; no lost marks under concurrent snapshots. */
class ConcurrencyTest {

    @Test
    void dirtyCellsLosesNoMarkWhileSnapshotsAreTaken() throws Exception {
        int gx = 461;
        int gy = 294;
        DirtyCells cells = new DirtyCells(0, 0, gx, gy);
        int threads = 8;
        int marksPerThread = 400_000;
        BitSet[] marked = new BitSet[threads];
        BitSet drained = new BitSet();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            marked[t] = new BitSet();
            Thread th = new Thread(() -> {
                Random rnd = new Random(1000 + id);
                try {
                    start.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int i = 0; i < marksPerThread; i++) {
                    int x = rnd.nextInt(gx);
                    int y = rnd.nextInt(gy);
                    // Mix the APIs: index, tile and tile rectangle.
                    switch (i % 3) {
                        case 0 -> cells.markIndex(x, y);
                        case 1 -> cells.markTile(x * 256 + rnd.nextInt(256), y * 256 + rnd.nextInt(256));
                        default -> cells.markTileRect(x * 256 + 3, y * 256 + 5, x * 256 + 200, y * 256 + 250);
                    }
                    marked[id].set(x * gy + y);
                }
            });
            ts.add(th);
            th.start();
        }
        long[] snap = new long[cells.words()];
        int snapshots = 0;
        start.countDown();
        while (ts.stream().anyMatch(Thread::isAlive)) {
            cells.snapshotAndClear(snap);
            snapshots++;
            for (int i = DirtyCells.nextSet(snap, 0); i >= 0; i = DirtyCells.nextSet(snap, i + 1)) {
                drained.set(i);
            }
            java.util.concurrent.locks.LockSupport.parkNanos(20_000);
        }
        for (Thread th : ts) {
            th.join();
        }
        cells.snapshotAndClear(snap);
        for (int i = DirtyCells.nextSet(snap, 0); i >= 0; i = DirtyCells.nextSet(snap, i + 1)) {
            drained.set(i);
        }
        BitSet all = new BitSet();
        for (BitSet b : marked) {
            all.or(b);
        }
        assertEquals(all, drained, "every marked cell appears in some snapshot");
        assertTrue(snapshots > 1, "snapshots ran concurrently: " + snapshots);
        cells.snapshotAndClear(snap);
        assertEquals(-1, DirtyCells.nextSet(snap, 0), "empty after draining");
        System.out.println("[concurrency] DirtyCells: " + threads + " threads x " + marksPerThread + " marks, "
                + snapshots + " concurrent snapshots, " + all.cardinality() + " distinct cells, none lost");
    }

    /**
     * One mark at a time on a single 64-bit word, each waiting until a snapshot has seen it, while
     * another thread snapshots that word as fast as it can. A snapshot that reads and then clears in
     * two steps (instead of one atomic exchange) loses a mark that lands in between; the marker
     * then never sees it acknowledged.
     */
    @Test
    void aMarkLandingDuringASnapshotIsNeverLost() throws Exception {
        DirtyCells cells = new DirtyCells(0, 0, 8, 8); // 64 cells: one word
        java.util.concurrent.atomic.AtomicLong seen = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        Thread snapper = new Thread(() -> {
            long[] snap = new long[1];
            while (!stop.get()) {
                cells.snapshotAndClear(snap);
                if (snap[0] != 0) {
                    seen.getAndUpdate(v -> v | snap[0]);
                }
            }
        });
        snapper.start();
        int marks = 0;
        int lost = 0;
        long deadline = System.nanoTime() + 3_000_000_000L;
        try {
            while (System.nanoTime() < deadline) {
                int bit = marks & 63;
                long mask = 1L << bit;
                seen.getAndUpdate(v -> v & ~mask);
                cells.markIndex(bit / 8, bit % 8);
                long wait = System.nanoTime() + 50_000_000L;
                while ((seen.get() & mask) == 0) {
                    if (System.nanoTime() > wait) {
                        lost++;
                        break;
                    }
                    Thread.onSpinWait();
                }
                marks++;
                if (lost > 0) {
                    break;
                }
            }
        } finally {
            stop.set(true);
            snapper.join();
        }
        System.out.println("[concurrency] single-word marks acknowledged by a concurrent snapshot: " + marks + ", lost " + lost);
        assertEquals(0, lost);
        assertTrue(marks > 10_000, "enough interleavings: " + marks);
    }

    @Test
    void dirtyCellsIgnoresOutOfRangeAndGarbageRectangles() {
        DirtyCells c = new DirtyCells(10, 20, 4, 3);
        c.markTile(10 * 256 - 1, 20 * 256);         // left of the grid
        c.markTile(14 * 256, 20 * 256);             // right of the grid
        c.markTileRect(10_000_000, 10_000_000, -10_000_000, -10_000_000); // BuildingDef defaults
        assertFalse(c.markTileRect(-100_000, -100_000, 100_000, 100_000, 5), "too large: refused");
        long[] snap = new long[c.words()];
        assertEquals(0, c.snapshotAndClear(snap));
        assertTrue(c.markTileRect(10 * 256 + 255, 20 * 256, 11 * 256, 20 * 256 + 256)); // spans 2x2 cells
        assertEquals(4, c.snapshotAndClear(snap));
        assertTrue(DirtyCells.isSet(snap, 0 * 3 + 0));
        assertTrue(DirtyCells.isSet(snap, 1 * 3 + 1));
        c.markTile(10 * 256 - 300, 20 * 256 + 10); // negative floorDiv path, still out of range
        c.markTile(13 * 256 + 1, 22 * 256 + 1);    // last cell
        assertEquals(1, c.snapshotAndClear(snap));
        assertTrue(DirtyCells.isSet(snap, 3 * 3 + 2));
    }

    @Test
    void dirtyCellsWorksWithNegativeCellCoordinates() {
        DirtyCells c = new DirtyCells(-3, -2, 5, 5);
        c.markTile(-3 * 256, -2 * 256);  // first cell
        c.markTile(-1, -1);               // cell (-1,-1) -> grid (2,1)
        long[] snap = new long[c.words()];
        assertEquals(2, c.snapshotAndClear(snap));
        assertTrue(DirtyCells.isSet(snap, 0));
        assertTrue(DirtyCells.isSet(snap, 2 * 5 + 1));
    }

    @Test
    void dirtySetLosesNoMarkWhileDrained() throws Exception {
        int threads = 6;
        int perThread = 200_000;
        List<Object> objects = new ArrayList<>();
        for (int i = 0; i < 50_000; i++) {
            objects.add(new Object());
        }
        DirtySet set = new DirtySet(1 << 20);
        List<Set<Object>> marked = new ArrayList<>();
        Set<Object> drained = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            marked.add(Collections.newSetFromMap(new IdentityHashMap<>()));
            Thread th = new Thread(() -> {
                Random rnd = new Random(77 + id);
                for (int i = 0; i < perThread; i++) {
                    Object o = objects.get(rnd.nextInt(objects.size()));
                    set.mark(o);
                    marked.get(id).add(o);
                }
            });
            ts.add(th);
            th.start();
        }
        int drains = 0;
        while (ts.stream().anyMatch(Thread::isAlive)) {
            assertFalse(set.drain(drained::add));
            drains++;
            java.util.concurrent.locks.LockSupport.parkNanos(20_000);
        }
        for (Thread th : ts) {
            th.join();
        }
        set.drain(drained::add);
        Set<Object> all = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Set<Object> s : marked) {
            all.addAll(s);
        }
        assertEquals(all.size(), drained.size());
        assertTrue(drained.containsAll(all));
        assertEquals(0, set.size());
        System.out.println("[concurrency] DirtySet: " + threads + " threads x " + perThread + " marks, " + drains
                + " concurrent drains, " + all.size() + " distinct objects, none lost");
    }

    @Test
    void dirtySetOverflowIsReportedNotSilentlyDropped() {
        DirtySet set = new DirtySet(10);
        for (int i = 0; i < 11; i++) {
            set.mark(new Object());
        }
        assertTrue(set.overflowed());
        List<Object> got = new ArrayList<>();
        assertTrue(set.drain(got::add), "drain reports the overflow");
        assertEquals(10, got.size());
        assertFalse(set.overflowed(), "reset after drain");
    }

    @Test
    void identityIntMapMatchesAReferenceUnderRandomOperations() {
        Random rnd = new Random(4242);
        IdentityIntMap map = new IdentityIntMap(16);
        IdentityHashMap<Object, Integer> ref = new IdentityHashMap<>();
        List<Object> keys = new ArrayList<>();
        for (int i = 0; i < 200_000; i++) {
            // Equal-but-distinct keys: identity semantics must keep them apart.
            keys.add(new String("k" + (i % 1000)));
        }
        for (int op = 0; op < 1_000_000; op++) {
            Object k = keys.get(rnd.nextInt(keys.size()));
            if (rnd.nextInt(3) == 0) {
                int v = rnd.nextInt(Integer.MAX_VALUE);
                Integer old = ref.put(k, v);
                assertEquals(old == null ? -1 : old, map.put(k, v));
            } else {
                Integer v = ref.get(k);
                assertEquals(v == null ? -1 : v, map.get(k));
            }
        }
        assertEquals(ref.size(), map.size());
        assertEquals(-1, map.get(new Object()));
    }

    @Test
    void identityIntMapForRealUsaZoneCountStaysAround8MiB() {
        int n = 445_635;
        IdentityIntMap map = new IdentityIntMap(n);
        Object[] zones = new Object[n];
        for (int i = 0; i < n; i++) {
            zones[i] = new Object();
            map.put(zones[i], i);
        }
        for (int i = 0; i < n; i++) {
            assertEquals(i, map.get(zones[i]));
        }
        long bytes = (long) map.capacity() * (4 + 4); // compressed reference + int per slot
        System.out.println("[identity map] " + n + " entries, " + map.capacity() + " slots, about " + (bytes >> 20) + " MiB");
        assertTrue(bytes <= 8L << 20, "slots x 8 bytes = " + bytes);
    }
}
