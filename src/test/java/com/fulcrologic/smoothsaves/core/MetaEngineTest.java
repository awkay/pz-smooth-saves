package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spec tests 2 (incremental property test), 3 (structure changes force a full write) and the
 * map_meta.bin half of 10 (performance), all on the real RealUSA fixture.
 */
class MetaEngineTest {
    /** Which file implementation the engines use; {@code MetaEnginePositionalTest} runs every test with the other one. */
    SaveFile.Factory files() {
        return SaveFile.MAPPED;
    }

    /**
     * p99 budget for an incremental save in the performance test. The spec's 5 ms is for the
     * memory-mapped design; positional writes make one system call per changed record and are
     * exposed to OS write-back jitter, so their subclass documents a wider p99 (median stays 5 ms).
     */
    long p99BudgetNanos() {
        return 5_000_000L;
    }

    @TempDir
    Path dir;

    final Object world = new Object();

    static byte[] expected(MetaSource src) {
        GrowableBuffer g = new GrowableBuffer(1 << 20);
        ByteBuffer b = g.fill(src::writeVanilla);
        return Arrays.copyOf(b.array(), b.position());
    }

    /** The file holds exactly the reference serialization followed by zero padding. */
    static void assertFileMatches(MetaEngine e, MetaSource src, Path p) throws IOException {
        byte[] want = expected(src);
        byte[] file = Files.readAllBytes(p);
        assertEquals(e.file().size(), file.length, "file length is the mapped size");
        assertEquals(want.length, e.file().dataLength(), "data length");
        int mismatch = Arrays.mismatch(want, Arrays.copyOf(file, want.length));
        assertEquals(-1, mismatch, "first differing byte");
        for (int i = want.length; i < file.length; i++) {
            if (file[i] != 0) {
                throw new AssertionError("padding byte " + i + " is " + file[i]);
            }
        }
    }

    /** Changes one random room or building field; returns the grid index of its cell. */
    static int randomChange(MetaModel m, Random rnd) {
        int rooms = m.roomStart[m.cells()];
        int blds = m.buildingStart[m.cells()];
        if (rnd.nextBoolean()) {
            int r = rnd.nextInt(rooms);
            m.roomFlags[r] = (short) (m.roomFlags[r] ^ (1 << rnd.nextInt(4)));
            return m.cellOfRoom(r);
        }
        int b = rnd.nextInt(blds);
        switch (rnd.nextInt(6)) {
            case 0 -> m.alarmed[b] ^= 1;
            case 1 -> m.keyId[b] = rnd.nextInt();
            case 2 -> m.seen[b] ^= 1;
            case 3 -> m.visited[b] ^= 1;
            case 4 -> m.lootRespawnHour[b] = rnd.nextInt(100_000);
            default -> m.alarmDecay[b] = rnd.nextInt();
        }
        return m.cellOfBuilding(b);
    }

    MetaEngine engine() {
        return new MetaEngine(1 << 20, 0, new Scratch(), files());
    }

    @Test
    void incrementalSavesOfRandomChangesEqualFullReserialization() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        MetaEngine.Result r = e.save(m, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind, r.toString());
        assertEquals("first save", r.fullReason);
        assertFileMatches(e, m, p);
        assertArrayEquals(Fixtures.bytes(Fixtures.meta()), Arrays.copyOf(Files.readAllBytes(p), Fixtures.meta().limit()),
                "first full write reproduces the game's file");

        Random rnd = new Random(20261215L);
        int gy = m.gridY();
        int totalChanges = 0;
        int totalCells = 0;
        for (int iter = 0; iter < 80; iter++) {
            int k = 1 + rnd.nextInt(40);
            BitSet cells = new BitSet();
            for (int c = 0; c < k; c++) {
                int cell = randomChange(m, rnd);
                cells.set(cell);
                e.dirty().markIndex(cell / gy, cell % gy);
            }
            if (iter % 4 == 0) {
                // Part 1 (safehouses, factions, ...) changes size both ways.
                byte[] p1 = new byte[Math.max(0, m.part1.length + rnd.nextInt(4001) - 2000)];
                rnd.nextBytes(p1);
                m.part1 = p1;
            }
            r = e.save(m, p, world);
            assertEquals(MetaEngine.Kind.INCREMENTAL, r.kind, "iteration " + iter + ": " + r);
            assertEquals(cells.cardinality(), r.cellsWritten);
            assertFileMatches(e, m, p);
            totalChanges += k;
            totalCells += r.cellsWritten;
        }
        System.out.println("[meta property] 80 incremental saves, " + totalChanges + " random field changes in "
                + totalCells + " cell rewrites, part 1 resized 20 times; every save byte-identical to a full re-serialization");
    }

    @Test
    void anUnmarkedChangeIsReportedByCheckWithItsCellAndHealed() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        e.save(m, p, world);
        Random rnd = new Random(5);
        int gy = m.gridY();
        int markedCell = randomChange(m, rnd);
        e.dirty().markIndex(markedCell / gy, markedCell % gy);
        int unmarkedCell;
        do {
            unmarkedCell = randomChange(m, rnd);
        } while (unmarkedCell == markedCell);
        MetaEngine.Result r = e.save(m, p, world);
        assertEquals(MetaEngine.Kind.INCREMENTAL, r.kind);
        e.check(m, r);
        assertTrue(r.check.startsWith("DIFF"), r.check);
        assertTrue(r.check.contains("healed by full write"), r.check);
        assertEquals(1, r.checkDiffs.size(), r.checkDiffs.toString());
        MetaFormat.CellDiff d = r.checkDiffs.getFirst();
        assertEquals(unmarkedCell, d.index());
        assertEquals(unmarkedCell / gy, d.gridX());
        assertEquals(m.minX + unmarkedCell / gy, d.worldCellX());
        assertTrue(d.bytesDiffering() >= 1);
        System.out.println("[meta check] reported: " + d);
        assertFileMatches(e, m, p);
        // After healing, a clean incremental save checks ok.
        MetaEngine.Result r2 = e.save(m, p, world);
        assertEquals(MetaEngine.Kind.INCREMENTAL, r2.kind);
        e.check(m, r2);
        assertEquals("ok", r2.check);
    }

    @Test
    void checkReportsWhetherTheDifferingCellWasMarked() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        e.save(m, p, world);
        int gy = m.gridY();
        int cell = randomChange(m, new Random(9));
        e.dirty().markIndex(cell / gy, cell % gy);
        MetaEngine.Result r = e.save(m, p, world);
        assertTrue(e.wasMarked(cell));
        int other = cell == 0 ? 1 : cell - 1;
        assertFalse(e.wasMarked(other));
        e.check(m, r);
        assertEquals("ok", r.check);
    }

    /** Re-encodes {@code m} with the header bounds moved by (dx, dy). */
    static MetaModel shifted(MetaModel m, int dx, int dy) {
        ByteBuffer b = ByteBuffer.wrap(expected(m));
        b.putInt(8, m.minX + dx).putInt(12, m.minY + dy).putInt(16, m.maxX + dx).putInt(20, m.maxY + dy);
        return MetaModel.parse(b);
    }

    /** Re-encodes {@code m} with one extra room (10 bytes) at the start of cell {@code cell}. */
    static MetaModel withExtraRoom(MetaModel m, int cell) {
        byte[] bytes = expected(m);
        MetaFormat.Layout l = MetaFormat.parseLayout(ByteBuffer.wrap(bytes));
        int at = l.cellOffset()[cell];
        ByteBuffer out = ByteBuffer.allocate(bytes.length + 10);
        out.put(bytes, 0, at);
        out.putInt(ByteBuffer.wrap(bytes).getInt(at) + 1);
        out.putLong(0x7777_0000_0000L).putShort((short) 1);
        out.put(bytes, at + 4, bytes.length - at - 4);
        return MetaModel.parse(out.flip());
    }

    @Test
    void structureChangesForceAFullWrite() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        assertEquals(MetaEngine.Kind.FULL, e.save(m, p, world).kind);

        // Different bounds.
        MetaModel moved = shifted(m, 1, 0);
        MetaEngine.Result r = e.save(moved, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertEquals("grid bounds changed", r.fullReason);
        assertFileMatches(e, moved, p);
        assertEquals(MetaEngine.Kind.INCREMENTAL, e.save(moved, p, world).kind);

        // A marked cell whose record length changed.
        int cell = m.cellOfBuilding(m.buildingStart[m.cells()] / 3);
        MetaModel grown = withExtraRoom(moved, cell);
        e.dirty().markIndex(cell / m.gridY(), cell % m.gridY());
        r = e.save(grown, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("length"), r.fullReason);
        assertFileMatches(e, grown, p);

        // The game's own full save rewrote the file (truncate + write, same inode).
        byte[] vanilla = expected(grown);
        try (FileOutputStream out = new FileOutputStream(p.toFile())) {
            out.write(vanilla);
        }
        r = e.save(grown, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("length changed"), r.fullReason);
        assertFileMatches(e, grown, p);

        // Another world (a different IsoMetaGrid object).
        r = e.save(grown, p, new Object());
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertEquals("different world", r.fullReason);

        // The file was deleted behind our back.
        Files.delete(p);
        r = e.save(grown, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertFileMatches(e, grown, p);
    }

    @Test
    void savePathChangeForcesAFullWriteToTheNewPath() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        MetaEngine e = engine();
        Path a = dir.resolve("a").resolve("map_meta.bin");
        Path b = dir.resolve("b").resolve("map_meta.bin");
        Files.createDirectories(a.getParent());
        Files.createDirectories(b.getParent());
        e.save(m, a, world);
        MetaEngine.Result r = e.save(m, b, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertEquals("save path changed", r.fullReason);
        assertFileMatches(e, m, b);
        assertTrue(e.isMapped(b));
        assertFalse(e.isMapped(a));
    }

    @Test
    void selfCheckMismatchDisablesTheEngineAndWritesNothing() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        // A source whose cell writer disagrees with the game's serialization for one cell with rooms.
        int target = m.cellOfRoom(m.roomStart[m.cells()] / 2);
        int cx = target / m.gridY();
        int cy = target % m.gridY();
        MetaSource broken = new MetaSource() {
            public int minX() { return m.minX(); }
            public int minY() { return m.minY(); }
            public int maxX() { return m.maxX(); }
            public int maxY() { return m.maxY(); }
            public int gridX() { return m.gridX(); }
            public int gridY() { return m.gridY(); }
            public void writeCell(int x, int y, ByteBuffer out) {
                int before = out.position();
                m.writeCell(x, y, out);
                if (x == cx && y == cy) {
                    out.put(before + 4 + 8, (byte) (out.get(before + 4 + 8) ^ 0x40));
                }
            }
            public void writePart1(ByteBuffer out) { m.writePart1(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
        };
        MetaEngine e = engine();
        MetaEngine.Result r = e.save(broken, p, world);
        assertEquals(MetaEngine.Kind.DISABLED, r.kind);
        assertTrue(r.fullReason.contains("self-check"), r.fullReason);
        assertTrue(r.fullReason.contains("grid(" + cx + "," + cy + ")"), r.fullReason);
        assertFalse(Files.exists(p), "nothing written: the game saves instead");
        assertEquals(MetaEngine.Kind.DISABLED, e.save(m, p, world).kind, "stays disabled for the session");
        assertNotNull(e.disabledReason());
        System.out.println("[meta self-check] " + r.fullReason);
    }

    @Test
    void aOneOffSelfCheckMismatchIsRetriedNotFatal() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        int target = m.cellOfRoom(m.roomStart[m.cells()] / 3);
        int cx = target / m.gridY();
        int cy = target % m.gridY();
        int[] calls = new int[1];
        // Like another thread flipping a flag between the game's serialization and ours, once.
        MetaSource racy = new MetaSource() {
            public int minX() { return m.minX(); }
            public int minY() { return m.minY(); }
            public int maxX() { return m.maxX(); }
            public int maxY() { return m.maxY(); }
            public int gridX() { return m.gridX(); }
            public int gridY() { return m.gridY(); }
            public void writeCell(int x, int y, ByteBuffer out) {
                int before = out.position();
                m.writeCell(x, y, out);
                if (x == cx && y == cy && calls[0]++ == 0) {
                    out.put(before + 4 + 9, (byte) (out.get(before + 4 + 9) ^ 1));
                }
            }
            public void writePart1(ByteBuffer out) { m.writePart1(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
        };
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        MetaEngine.Result r = e.save(racy, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind, r.toString());
        assertEquals(2, r.selfCheckAttempts);
        assertFileMatches(e, m, p);
    }

    @Test
    void aCheckDifferenceWhoseHealFailsIsReportedSoTheGameSaves() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        int target = m.cellOfRoom(m.roomStart[m.cells()] / 4);
        int cx = target / m.gridY();
        int cy = target % m.gridY();
        boolean[] drift = {false};
        // After the first save our cell writer starts disagreeing with the game (a format drift):
        // the heal's self-check then fails twice.
        MetaSource src = new MetaSource() {
            public int minX() { return m.minX(); }
            public int minY() { return m.minY(); }
            public int maxX() { return m.maxX(); }
            public int maxY() { return m.maxY(); }
            public int gridX() { return m.gridX(); }
            public int gridY() { return m.gridY(); }
            public void writeCell(int x, int y, ByteBuffer out) {
                int before = out.position();
                m.writeCell(x, y, out);
                if (drift[0] && x == cx && y == cy) {
                    out.put(before + 4 + 9, (byte) (out.get(before + 4 + 9) ^ 2));
                }
            }
            public void writePart1(ByteBuffer out) { m.writePart1(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
        };
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        assertEquals(MetaEngine.Kind.FULL, e.save(src, p, world).kind);
        randomChange(m, new Random(3)); // not marked
        drift[0] = true;
        MetaEngine.Result r = e.save(src, p, world);
        assertEquals(MetaEngine.Kind.INCREMENTAL, r.kind);
        e.check(src, r);
        assertTrue(r.check.startsWith("DIFF"), r.check);
        assertTrue(r.healFailed, r.check);
        assertTrue(r.check.contains("heal failed"), r.check);
        assertNotNull(e.disabledReason());
        assertFalse(e.isMapped(p), "nothing of ours is left open; the game writes the file");
    }

    @Test
    void theFileNeverExceedsWhatTheGameCanReadBack() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        int len = Fixtures.meta().limit();
        Path p = dir.resolve("map_meta.bin");
        // Room for the data plus a little padding: padding is capped at the limit.
        MetaEngine e = new MetaEngine(1 << 20, len + 1000, new Scratch(), files());
        MetaEngine.Result r = e.save(m, p, world);
        assertEquals(MetaEngine.Kind.FULL, r.kind);
        assertTrue(Files.size(p) <= len + 1000, "file " + Files.size(p));
        assertFileMatches(e, m, p);
        // Part 1 grows past the limit: full write, which refuses (the game could not load it).
        m.part1 = new byte[m.part1.length + 5000];
        r = e.save(m, p, world);
        assertEquals(MetaEngine.Kind.DISABLED, r.kind, r.toString());
        assertTrue(r.fullReason.contains("reads back at most"), r.fullReason);
        // A world too large from the start is never written by us.
        Path q = dir.resolve("q").resolve("map_meta.bin");
        Files.createDirectories(q.getParent());
        MetaEngine small = new MetaEngine(0, len - 1, new Scratch(), files());
        assertEquals(MetaEngine.Kind.DISABLED, small.save(MetaModel.parse(Fixtures.meta()), q, world).kind);
        assertFalse(Files.exists(q));
    }

    /**
     * What a hot save writes in practice: the loaded area (152 squares in vanilla) plus the 256-square
     * margin covers a 3x3 window of cells (area inside one cell) up to 4x4 (area on a cell corner).
     * Sizes of every such window on the fixture, and the save time for the largest 4x4 window.
     */
    @Test
    void windowSizesAndTimesOnTheFixture() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        MetaFormat.Layout l = MetaFormat.parseLayout(Fixtures.meta());
        int gx = m.gridX();
        int gy = m.gridY();
        StringBuilder out = new StringBuilder("[meta windows]");
        int[] best = null;
        for (int w : new int[]{3, 4}) {
            List<Long> sums = new ArrayList<>();
            long max = 0;
            for (int x = 0; x + w <= gx; x++) {
                for (int y = 0; y + w <= gy; y++) {
                    long sum = 0;
                    boolean data = false;
                    for (int dx = 0; dx < w; dx++) {
                        for (int dy = 0; dy < w; dy++) {
                            int len = l.cellLength((x + dx) * gy + y + dy);
                            sum += len;
                            data |= len > 8;
                        }
                    }
                    if (data) {
                        sums.add(sum);
                    }
                    if (sum > max) {
                        max = sum;
                        if (w == 4) {
                            best = new int[]{x, y};
                        }
                    }
                }
            }
            java.util.Collections.sort(sums);
            out.append(String.format(" %dx%d: max %s, p90 %s, median %s (of %d windows with data);", w, w, Log.bytes(max),
                    Log.bytes(sums.get((int) (sums.size() * 0.9))), Log.bytes(sums.get(sums.size() / 2)), sums.size()));
        }
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        e.save(m, p, world);
        long[] t = new long[200];
        long[] flush = new long[200];
        for (int i = 0; i < t.length; i++) {
            for (int dx = 0; dx < 4; dx++) {
                for (int dy = 0; dy < 4; dy++) {
                    e.dirty().markIndex(best[0] + dx, best[1] + dy);
                }
            }
            MetaEngine.Result r = e.save(m, p, world);
            assertEquals(16, r.cellsWritten);
            t[i] = r.nanos;
            long f0 = System.nanoTime();
            e.file().force(); // what the World Streamer thread does after a hot save
            flush[i] = System.nanoTime() - f0;
        }
        long[] fl = Arrays.copyOfRange(flush, 20, flush.length);
        Arrays.sort(fl);
        long[] warm = Arrays.copyOfRange(t, 20, t.length);
        Arrays.sort(warm);
        out.append(" largest 4x4 window saved (").append(files().name()).append("): median ").append(Log.ms(warm[warm.length / 2]))
                .append(", max ").append(Log.ms(warm[warm.length - 1]))
                .append("; flush after it (streamer thread): median ").append(Log.ms(fl[fl.length / 2]))
                .append(", max ").append(Log.ms(fl[fl.length - 1]));
        System.out.println(out);
        assertFileMatches(e, m, p);
    }

    @Test
    void performanceOnTheFixture() throws IOException {
        MetaModel m = MetaModel.parse(Fixtures.meta());
        Path p = dir.resolve("map_meta.bin");
        MetaEngine e = engine();
        List<Long> fulls = new ArrayList<>();
        Object w = null;
        for (int i = 0; i < 3; i++) {
            w = new Object();
            MetaEngine.Result r = e.save(m, p, w);
            assertEquals(MetaEngine.Kind.FULL, r.kind);
            fulls.add(r.nanos);
        }
        // The 10 largest cells: the worst case for "10 dirty cells".
        Integer[] order = new Integer[m.cells()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        MetaFormat.Layout l = e.layout();
        Arrays.sort(order, (a, b) -> Integer.compare(l.cellLength(b), l.cellLength(a)));
        int gy = m.gridY();
        long bytes10 = 0;
        for (int i = 0; i < 10; i++) {
            bytes10 += l.cellLength(order[i]);
        }
        Random rnd = new Random(1);
        long[] inc = new long[300];
        long[] checks = new long[5];
        for (int i = 0; i < inc.length; i++) {
            for (int k = 0; k < 10; k++) {
                int c = order[k];
                e.dirty().markIndex(c / gy, c % gy);
                if (m.roomStart[c + 1] > m.roomStart[c]) {
                    m.roomFlags[m.roomStart[c] + rnd.nextInt(m.roomStart[c + 1] - m.roomStart[c])] ^= 1;
                }
            }
            MetaEngine.Result r = e.save(m, p, w);
            assertEquals(MetaEngine.Kind.INCREMENTAL, r.kind, r.toString());
            inc[i] = r.nanos;
            if (i >= inc.length - checks.length) {
                e.check(m, r);
                assertEquals("ok", r.check);
                checks[i - (inc.length - checks.length)] = r.checkNanos;
            }
        }
        long[] warm = Arrays.copyOfRange(inc, 50, inc.length);
        Arrays.sort(warm);
        long median = warm[warm.length / 2];
        long p99 = warm[(int) (warm.length * 0.99)];
        long max = warm[warm.length - 1];
        Arrays.sort(checks);
        System.out.printf("[meta perf] full write (ours + game-style reference + compare + file + map): %s; "
                        + "incremental 10 largest cells (%s) + part 1: median %s p99 %s max %s; check (full reference serialization + compare): median %s%n",
                fulls.stream().map(Log::ms).toList(), Log.bytes(bytes10), Log.ms(median), Log.ms(p99), Log.ms(max),
                Log.ms(checks[checks.length / 2]));
        assertTrue(median < 5_000_000L, "median incremental " + Log.ms(median));
        assertTrue(p99 < p99BudgetNanos(), "p99 incremental " + Log.ms(p99));
    }
}
