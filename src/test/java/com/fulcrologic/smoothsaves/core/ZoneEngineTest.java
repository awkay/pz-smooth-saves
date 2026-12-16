package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spec tests 5 (zone incremental property tests) and the map_zone.bin half of 10, on the real
 * RealUSA fixture. "Equal" means normalized-equal to the game-style full serialization
 * ({@link ZoneModel#writeVanilla}, which uses a HashSet-ordered string table like the game).
 */
class ZoneEngineTest {
    /** Which file implementation the engines use; {@code ZoneEnginePositionalTest} runs every test with the other one. */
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

    ZoneEngine engine() {
        return new ZoneEngine(1 << 20, 0, new Scratch(), files());
    }

    static byte[] vanilla(ZoneSource src) {
        GrowableBuffer g = new GrowableBuffer(1 << 20);
        ByteBuffer b = g.fill(src::writeVanilla);
        return Arrays.copyOf(b.array(), b.position());
    }

    static void assertFileEquivalent(ZoneEngine e, ZoneSource src, Path p) throws IOException {
        byte[] file = Files.readAllBytes(p);
        assertEquals(e.file().size(), file.length);
        int len = (int) e.file().dataLength();
        for (int i = len; i < file.length; i++) {
            if (file[i] != 0) {
                throw new AssertionError("padding byte " + i + " is " + file[i]);
            }
        }
        byte[] want = vanilla(src);
        ZoneFormat.Comparison c = ZoneFormat.compareNormalized(ByteBuffer.wrap(file), len, ByteBuffer.wrap(want), want.length, 5);
        assertTrue(c.equal(), c.summary() + " " + c.diffs());
        // The file must also parse to exactly its own data length (nothing trailing inside the data).
        assertEquals(len, ZoneFormat.parseLayout(ByteBuffer.wrap(file, 0, len).slice()).end());
    }

    static void mark(ZoneEngine e, ZoneModel m, int i) {
        e.mark(m.zones.get(i));
    }

    @Test
    void incrementalSavesOfRandomChangesAreNormalizedEqualToAFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind, r.toString());
        assertFileEquivalent(e, m, p);
        List<String> strings = new ArrayList<>(m.usage().keySet());
        List<String> tableBefore = new ArrayList<>(e.table().strings());

        Random rnd = new Random(1215);
        int[] stats = new int[6];
        for (int iter = 0; iter < 60; iter++) {
            int ops = 1 + rnd.nextInt(60);
            for (int k = 0; k < ops; k++) {
                int i = rnd.nextInt(m.zones.size());
                ZoneModel.Zone z = m.zones.get(i);
                switch (rnd.nextInt(10)) {
                    case 0, 1 -> { z.hourLastSeen = rnd.nextInt(1_000_000); mark(e, m, i); stats[0]++; }
                    case 2, 3 -> { z.lastActionTimestamp = rnd.nextInt(); mark(e, m, i); stats[0]++; }
                    case 4 -> { z.haveConstruction ^= 1; mark(e, m, i); stats[0]++; }
                    case 5 -> {
                        // Rename to an existing string (the game's renames: fishing zones, etc.).
                        switch (rnd.nextInt(3)) {
                            case 0 -> z.name = strings.get(rnd.nextInt(strings.size()));
                            case 1 -> z.type = strings.get(rnd.nextInt(strings.size()));
                            default -> z.originalName = strings.get(rnd.nextInt(strings.size()));
                        }
                        mark(e, m, i);
                        stats[1]++;
                    }
                    case 6 -> {
                        // Geometry moved but same length (only multiplayer does this; the whole record is rewritten).
                        z.x += rnd.nextInt(10) - 5;
                        mark(e, m, i);
                        stats[2]++;
                    }
                    case 7 -> {
                        // Appended zone: a copy with a new id, existing strings, not marked.
                        ZoneModel.Zone c = z.copy();
                        c.msb = rnd.nextLong();
                        c.lsb = rnd.nextLong();
                        c.hourLastSeen = rnd.nextInt(1000);
                        m.zones.add(c);
                        stats[3]++;
                    }
                    case 8 -> {
                        // Spawned-zombie section: add, change, remove entries (names are free text).
                        List<ZoneFormat.Spawned> s = new ArrayList<>(m.spawned);
                        if (s.isEmpty() || rnd.nextBoolean()) {
                            long[] u = new long[2 * (1 + rnd.nextInt(5))];
                            for (int j = 0; j < u.length; j++) {
                                u[j] = rnd.nextLong();
                            }
                            s.add(new ZoneFormat.Spawned("zone-" + rnd.nextInt(1000) + "-é", u));
                        } else {
                            s.remove(rnd.nextInt(s.size()));
                        }
                        m.spawned = s;
                        stats[4]++;
                    }
                    default -> {
                        // The same zone marked many times (and an unrelated object marked): harmless.
                        mark(e, m, i);
                        mark(e, m, i);
                        e.mark(new Object());
                        stats[5]++;
                    }
                }
            }
            r = e.save(m, p, world);
            assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind, "iteration " + iter + ": " + r);
            assertFileEquivalent(e, m, p);
        }
        assertEquals(tableBefore, e.table().strings(), "no full write happened, the table is unchanged");
        System.out.println("[zones property] 60 incremental saves: " + stats[0] + " field changes, " + stats[1]
                + " renames to existing strings, " + stats[2] + " same-length geometry changes, " + stats[3]
                + " appended zones, " + stats[4] + " spawned-section changes, " + stats[5]
                + " duplicate/foreign marks; all normalized-equal to a full write; zones now " + m.zones.size());
    }

    @Test
    void newStringsForceAFullWriteAndKeepTheTableStable() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        List<String> before = new ArrayList<>(e.table().strings());
        m.zones.get(123).name = "BrandNewFishingZone";
        mark(e, m, 123);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.startsWith("new string 'BrandNewFishingZone'"), r.fullReason);
        assertFileEquivalent(e, m, p);
        List<String> after = e.table().strings();
        assertEquals(before.size() + 1, after.size());
        assertEquals(before, after.subList(0, before.size()), "existing strings keep their indices");
        assertEquals("BrandNewFishingZone", after.getLast());

        // A new string in an appended zone also forces a full write.
        ZoneModel.Zone c = m.zones.get(5).copy();
        c.type = "AnotherNewType";
        m.zones.add(c);
        r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("appended"), r.fullReason);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void removalsAndReordersForceAFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);

        m.zones.remove(1000);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.startsWith("zones removed"), r.fullReason);
        assertFileEquivalent(e, m, p);

        // Remove one, add one: same size, but the last known zone moved.
        m.zones.remove(2000);
        m.zones.add(m.zones.get(7).copy());
        r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("reordered or removed"), r.fullReason);
        assertFileEquivalent(e, m, p);

        // A removal signalled by the hook (IsoMetaGrid.removeZone) even if the counts look fine.
        e.markStructureChanged("zone removed");
        r = e.save(m, p, world);
        assertEquals("zone removed", r.fullReason);

        // A different zones list object (world reloaded).
        ZoneModel m2 = ZoneModel.parse(Fixtures.zone());
        r = e.save(m2, p, world);
        assertEquals("zones list replaced", r.fullReason);
        assertFileEquivalent(e, m2, p);
    }

    @Test
    void recordLengthChangeForcesAFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        int poly = -1;
        for (int i = 0; i < m.zones.size(); i++) {
            if (m.zones.get(i).geom == ZoneFormat.GEOM_POLYLINE) {
                poly = i;
                break;
            }
        }
        assertTrue(poly >= 0, "fixture has polylines");
        ZoneModel.Zone z = m.zones.get(poly);
        z.points = Arrays.copyOf(z.points, z.points.length + 2);
        mark(e, m, poly);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("record length"), r.fullReason);
        assertFileEquivalent(e, m, p);
        // Dispose() clears the points: same effect.
        z.points = new int[0];
        mark(e, m, poly);
        r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void guardAndIdentityChangesForceAFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        try (FileOutputStream out = new FileOutputStream(p.toFile())) {
            out.write(vanilla(m));
        }
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("length changed"), r.fullReason);
        Object world2 = new Object();
        r = e.save(m, p, world2);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertEquals("different world", r.fullReason);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, e.save(m, p, world2).kind);
        Files.delete(p);
        r = e.save(m, p, world2);
        assertEquals("file missing", r.fullReason);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void anUnmarkedChangeIsReportedByCheckAndHealed() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        m.zones.get(42).hourLastSeen += 3;           // marked
        mark(e, m, 42);
        m.zones.get(4242).lastActionTimestamp += 7;  // not marked
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
        e.check(m, r);
        assertTrue(r.check.startsWith("DIFF(1 zones differ)"), r.check);
        assertTrue(r.check.endsWith("healed by full write"), r.check);
        ZoneFormat.ZoneDiff d = r.checkDiffs.getFirst();
        assertEquals(4242, d.index());
        assertTrue(d.fields().startsWith("lastActionTimestamp"), d.fields());
        assertTrue(d.fields().endsWith("[NOT marked]"), d.fields());
        System.out.println("[zones check] reported: " + d);
        assertFileEquivalent(e, m, p);
        r = e.save(m, p, world);
        e.check(m, r);
        assertEquals("ok", r.check);
    }

    @Test
    void selfCheckMismatchDisablesTheEngine() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneSource broken = new ZoneSource() {
            public int zoneCount() { return m.zoneCount(); }
            public Object zoneRef(int i) { return m.zoneRef(i); }
            public String name(int i) { return m.name(i); }
            public String type(int i) { return m.type(i); }
            public String originalName(int i) { return m.originalName(i); }
            public void writeRecord(int i, ByteBuffer out, StringTable t) {
                int at = out.position();
                m.writeRecord(i, out, t);
                if (i == 777) {
                    out.putInt(at + 4, out.getInt(at + 4) + 1); // x off by one
                }
            }
            public void writeSpawned(ByteBuffer out) { m.writeSpawned(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
            public Object listIdentity() { return m.listIdentity(); }
        };
        ZoneEngine e = engine();
        ZoneEngine.Result r = e.save(broken, p, world);
        assertEquals(ZoneEngine.Kind.DISABLED, r.kind);
        assertTrue(r.fullReason.contains("zone #777"), r.fullReason);
        assertFalse(Files.exists(p));
        assertEquals(ZoneEngine.Kind.DISABLED, e.save(m, p, world).kind);
        System.out.println("[zones self-check] " + r.fullReason);
    }

    @Test
    void marksBeforeTheFirstFullWriteAreIgnored() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        ZoneEngine e = engine();
        for (ZoneModel.Zone z : m.zones) {
            e.mark(z); // e.g. Zone.load calling setOriginalName for every zone while a world loads
        }
        assertFalse(e.armed());
        Path p = dir.resolve("map_zone.bin");
        e.save(m, p, world);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
        assertEquals(0, r.zonesWritten);
    }

    @Test
    void aOneOffSelfCheckMismatchIsRetriedNotFatal() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        int[] calls = new int[1];
        ZoneSource racy = new ZoneSource() {
            public int zoneCount() { return m.zoneCount(); }
            public Object zoneRef(int i) { return m.zoneRef(i); }
            public String name(int i) { return m.name(i); }
            public String type(int i) { return m.type(i); }
            public String originalName(int i) { return m.originalName(i); }
            public void writeRecord(int i, ByteBuffer out, StringTable t) {
                int at = out.position();
                m.writeRecord(i, out, t);
                if (i == 99 && calls[0]++ == 0) {
                    out.putInt(at + 4, out.getInt(at + 4) + 1);
                }
            }
            public void writeSpawned(ByteBuffer out) { m.writeSpawned(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
            public Object listIdentity() { return m.listIdentity(); }
        };
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        ZoneEngine.Result r = e.save(racy, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind, r.toString());
        assertEquals(2, r.selfCheckAttempts);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void aCheckDifferenceWhoseHealFailsIsReportedSoTheGameSaves() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        boolean[] drift = {false};
        ZoneSource src = new ZoneSource() {
            public int zoneCount() { return m.zoneCount(); }
            public Object zoneRef(int i) { return m.zoneRef(i); }
            public String name(int i) { return m.name(i); }
            public String type(int i) { return m.type(i); }
            public String originalName(int i) { return m.originalName(i); }
            public void writeRecord(int i, ByteBuffer out, StringTable t) {
                int at = out.position();
                m.writeRecord(i, out, t);
                if (drift[0] && i == 321) {
                    out.putInt(at + 8, out.getInt(at + 8) + 1);
                }
            }
            public void writeSpawned(ByteBuffer out) { m.writeSpawned(out); }
            public void writeVanilla(ByteBuffer out) { m.writeVanilla(out); }
            public Object listIdentity() { return m.listIdentity(); }
        };
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        assertEquals(ZoneEngine.Kind.FULL, e.save(src, p, world).kind);
        m.zones.get(9000).hourLastSeen += 1; // not marked
        drift[0] = true;
        ZoneEngine.Result r = e.save(src, p, world);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
        e.check(src, r);
        assertTrue(r.healFailed, r.check);
        assertTrue(r.check.contains("heal failed"), r.check);
        assertTrue(e.disabledReason() != null);
        assertFalse(e.isMapped(p));
    }

    @Test
    void aFishingSessionCausesNoFullWritesAfterTheFirst() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        assertEquals(ZoneEngine.Kind.FULL, e.save(m, p, world).kind);
        Random rnd = new Random(77);
        List<ZoneModel.Zone> fishing = new ArrayList<>();
        int catches = 0;
        int resets = 0;
        int grass = 0;
        int fulls = 0;
        int maxCount = 0;
        for (int save = 0; save < 300; save++) {
            // FishSchoolManager.getOrCreateFishingZone: registerZone("0", "Fishing", ...).
            if (fishing.isEmpty() || rnd.nextInt(10) == 0) {
                ZoneModel.Zone z = m.zones.get(rnd.nextInt(1000)).copy();
                z.name = "0";
                z.originalName = "0";
                z.type = "Fishing";
                z.geom = 0;
                z.points = new int[0];
                z.msb = rnd.nextLong();
                m.zones.add(z);
                fishing.add(z);
            }
            // IsoGridSquare.removeGrass: registerZone("", "GrassRegrowth", ...).
            if (rnd.nextInt(7) == 0) {
                ZoneModel.Zone g = m.zones.get(rnd.nextInt(1000)).copy();
                g.name = "";
                g.originalName = "";
                g.type = "GrassRegrowth";
                g.geom = 0;
                g.points = new int[0];
                m.zones.add(g);
                grass++;
            }
            // catchFish: name = originalName = String.valueOf(n + 1); updateFishingData resets to "0".
            for (int k = 0; k < 1 + rnd.nextInt(4); k++) {
                ZoneModel.Zone z = fishing.get(rnd.nextInt(fishing.size()));
                if (rnd.nextInt(40) == 0) {
                    z.name = "0";
                    resets++;
                } else {
                    int n = Integer.parseInt(z.name) + 1;
                    z.name = String.valueOf(n);
                    z.originalName = String.valueOf(n);
                    maxCount = Math.max(maxCount, n);
                    catches++;
                }
                e.mark(z);
            }
            ZoneEngine.Result r = e.save(m, p, world);
            if (r.kind != ZoneEngine.Kind.INCREMENTAL) {
                fulls++;
            }
        }
        assertFileEquivalent(e, m, p);
        System.out.println("[zones fishing] 300 saves, " + fishing.size() + " fishing zones, " + catches + " catches (counts up to "
                + maxCount + "), " + resets + " resets, " + grass + " grass-regrowth zones: " + fulls + " full writes after the first");
        assertEquals(0, fulls);
    }

    @Test
    void stringsAreNeverDroppedDuringASessionSoANewOneCostsOneFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        ZoneModel.Zone z = m.zones.get(4000);
        String old = z.name;
        z.name = "1500"; // beyond the seeded catch counts
        e.mark(z);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("1500"), r.fullReason);
        List<String> table = new ArrayList<>(e.table().strings());
        z.name = old;
        e.mark(z);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, e.save(m, p, world).kind);
        // A full write for another reason keeps "1500" (now unused) at its index.
        e.requestFull("test");
        r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertEquals("test", r.fullReason);
        assertEquals(table, e.table().strings());
        z.name = "1500";
        e.mark(z);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, e.save(m, p, world).kind);
        assertFileEquivalent(e, m, p);
        assertTrue(e.table().strings().containsAll(StringTable.DEFAULT_SEEDS));
    }

    @Test
    void aSwapOfTwoZonesAtSampledPositionsForcesAFullWrite() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        // Position 0 is always sampled; swap it with position 1 (same count, same last zone).
        Collections.swap(m.zones, 0, 1);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.FULL, r.kind);
        assertTrue(r.fullReason.contains("reordered"), r.fullReason);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void aZoneListedTwiceIsRewrittenAtEveryIndex() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        ZoneModel.Zone twice = m.zones.get(5);
        m.zones.add(20, twice);
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        assertEquals(ZoneEngine.Kind.FULL, e.save(m, p, world).kind);
        twice.hourLastSeen += 99;
        e.mark(twice);
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
        assertEquals(2, r.zonesWritten);
        assertFileEquivalent(e, m, p);
    }

    @Test
    void appendsAreWrittenInOneBlockWithTheCountLast() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        // Little padding, so the append must grow the file first.
        ZoneEngine e = new ZoneEngine(0, 0, new Scratch(), files());
        e.save(m, p, world);
        long sizeBefore = e.file().size();
        for (int i = 0; i < 2000; i++) {
            m.zones.add(m.zones.get(i).copy());
        }
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
        assertEquals(2000, r.zonesAppended);
        assertTrue(e.file().size() > sizeBefore, "file grew");
        assertFileEquivalent(e, m, p);
    }

    @Test
    void theFileNeverExceedsWhatTheGameCanReadBack() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        // Our file is a little larger than the game's (seeded strings): measure it first.
        Path probe = dir.resolve("probe").resolve("map_zone.bin");
        Files.createDirectories(probe.getParent());
        ZoneEngine measure = engine();
        int len = measure.save(m, probe, world).dataLength;
        ZoneEngine e = new ZoneEngine(1 << 20, len + 200, new Scratch(), files());
        assertEquals(ZoneEngine.Kind.FULL, e.save(m, p, world).kind);
        assertTrue(Files.size(p) <= len + 200);
        for (int i = 0; i < 10; i++) {
            m.zones.add(m.zones.get(i).copy()); // about 50 bytes each: past the limit
        }
        ZoneEngine.Result r = e.save(m, p, world);
        assertEquals(ZoneEngine.Kind.DISABLED, r.kind, r.toString());
        assertTrue(r.fullReason.contains("reads back at most"), r.fullReason);
    }

    /**
     * The zone fallback rewrites every zone registered in the cells under the loaded area (1x1 to
     * 2x2 cells, no margin). Distinct zones per 2x2 window on the fixture (by zone bounds), and the
     * save time when the largest such set is dirty.
     */
    @Test
    void areaWindowZoneCountsAndTimeOnTheFixture() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        int minCx = Integer.MAX_VALUE;
        int minCy = Integer.MAX_VALUE;
        int maxCx = Integer.MIN_VALUE;
        int maxCy = Integer.MIN_VALUE;
        for (ZoneModel.Zone z : m.zones) {
            minCx = Math.min(minCx, Math.floorDiv(z.x, 256));
            minCy = Math.min(minCy, Math.floorDiv(z.y, 256));
            maxCx = Math.max(maxCx, Math.floorDiv(z.x + Math.max(0, z.w - 1), 256));
            maxCy = Math.max(maxCy, Math.floorDiv(z.y + Math.max(0, z.h - 1), 256));
        }
        int w = maxCx - minCx + 1;
        int h = maxCy - minCy + 1;
        java.util.Map<Long, List<Integer>> byCell = new java.util.HashMap<>();
        for (int i = 0; i < m.zones.size(); i++) {
            ZoneModel.Zone z = m.zones.get(i);
            int x1 = Math.floorDiv(z.x, 256);
            int y1 = Math.floorDiv(z.y, 256);
            int x2 = Math.floorDiv(z.x + Math.max(0, z.w - 1), 256);
            int y2 = Math.floorDiv(z.y + Math.max(0, z.h - 1), 256);
            for (int cx = x1; cx <= x2; cx++) {
                for (int cy = y1; cy <= y2; cy++) {
                    byCell.computeIfAbsent(((long) cx << 32) | (cy & 0xffffffffL), k -> new ArrayList<>()).add(i);
                }
            }
        }
        List<Integer> counts = new ArrayList<>();
        java.util.Set<Integer> bestSet = java.util.Set.of();
        for (long key : byCell.keySet()) {
            int cx = (int) (key >> 32);
            int cy = (int) key;
            java.util.Set<Integer> set = new java.util.HashSet<>();
            for (int dx = 0; dx < 2; dx++) {
                for (int dy = 0; dy < 2; dy++) {
                    set.addAll(byCell.getOrDefault(((long) (cx + dx) << 32) | ((cy + dy) & 0xffffffffL), List.of()));
                }
            }
            counts.add(set.size());
            if (set.size() > bestSet.size()) {
                bestSet = set;
            }
        }
        java.util.Collections.sort(counts);
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        e.save(m, p, world);
        long[] t = new long[200];
        for (int it = 0; it < t.length; it++) {
            for (int i : bestSet) {
                e.mark(m.zones.get(i));
            }
            ZoneEngine.Result r = e.save(m, p, world);
            assertEquals(bestSet.size(), r.zonesWritten);
            t[it] = r.nanos;
        }
        long[] warm = Arrays.copyOfRange(t, 20, t.length);
        Arrays.sort(warm);
        System.out.printf("[zones windows] zones per 2x2 cell window (%dx%d cells with zones): max %d, p90 %d, median %d;"
                        + " largest window rewritten (%s): median %s, max %s%n", w, h, counts.getLast(),
                counts.get((int) (counts.size() * 0.9)), counts.get(counts.size() / 2), files().name(),
                Log.ms(warm[warm.length / 2]), Log.ms(warm[warm.length - 1]));
        assertFileEquivalent(e, m, p);
    }

    @Test
    void performanceOnTheFixture() throws IOException {
        ZoneModel m = ZoneModel.parse(Fixtures.zone());
        Path p = dir.resolve("map_zone.bin");
        ZoneEngine e = engine();
        List<String> fulls = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ZoneEngine.Result r = e.save(m, p, i == 2 ? world : new Object());
            assertEquals(ZoneEngine.Kind.FULL, r.kind);
            fulls.add(Log.ms(r.nanos));
        }
        Random rnd = new Random(3);
        long[] inc = new long[300];
        long[] checks = new long[5];
        for (int it = 0; it < inc.length; it++) {
            for (int k = 0; k < 100; k++) {
                int i = rnd.nextInt(m.zones.size());
                m.zones.get(i).hourLastSeen++;
                mark(e, m, i);
            }
            ZoneEngine.Result r = e.save(m, p, world);
            assertEquals(ZoneEngine.Kind.INCREMENTAL, r.kind);
            inc[it] = r.nanos;
            if (it >= inc.length - checks.length) {
                e.check(m, r);
                assertEquals("ok", r.check);
                checks[it - (inc.length - checks.length)] = r.checkNanos;
            }
        }
        long[] warm = Arrays.copyOfRange(inc, 50, inc.length);
        Arrays.sort(warm);
        long median = warm[warm.length / 2];
        long p99 = warm[(int) (warm.length * 0.99)];
        Arrays.sort(checks);
        System.out.printf("[zones perf] full write (reference + ours + normalized compare + identity map + file + map): %s; "
                        + "incremental 100 dirty zones + spawned section: median %s p99 %s max %s; check: median %s%n",
                fulls, Log.ms(median), Log.ms(p99), Log.ms(warm[warm.length - 1]), Log.ms(checks[checks.length / 2]));
        assertTrue(median < 5_000_000L);
        assertTrue(p99 < p99BudgetNanos(), "p99 incremental " + Log.ms(p99));
    }
}
