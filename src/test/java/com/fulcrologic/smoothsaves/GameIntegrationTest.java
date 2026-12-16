package com.fulcrologic.smoothsaves;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fulcrologic.smoothsaves.core.Config;
import com.fulcrologic.smoothsaves.core.Log;
import com.fulcrologic.smoothsaves.core.MetaEngine;
import com.fulcrologic.smoothsaves.core.ZoneEngine;
import com.fulcrologic.smoothsaves.core.ZoneFormat;
import gnu.trove.list.array.TIntArrayList;
import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import zombie.iso.BuildingDef;
import zombie.iso.IsoMetaCell;
import zombie.iso.IsoMetaGrid;
import zombie.iso.IsoWorld;
import zombie.iso.LotHeader;
import zombie.iso.MapFiles;
import zombie.iso.RoomDef;
import zombie.iso.SaveBufferMap;
import zombie.iso.zones.Zone;
import zombie.iso.zones.ZoneGeometryType;
import zombie.network.GameClient;
import zombie.util.ByteBufferPooledObject;

/**
 * Spec test 9: the real game classes (from the installed game jar) on a synthetic world. Our cell
 * writer and the game's IsoMetaGrid.savePart/saveZone must agree, and SmoothSaves must keep the
 * files equal to the game's own serialization through hooks, area marks, appends, check mode,
 * full-save notifications and fallbacks. The hooks are called the way the inlined advice calls
 * them (ZombieBuddy itself cannot run here).
 */
class GameIntegrationTest {
    @TempDir
    Path dir;

    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    SmoothSaves s;
    IsoMetaGrid g;
    final List<RoomDef> rooms = new ArrayList<>();
    final List<BuildingDef> buildings = new ArrayList<>();
    final List<Zone> zones = new ArrayList<>();
    final List<String> names = List.of("Forest", "DeepForest", "Nav", "TownZone", "", "Farm", "RUSA_Wild", "Vegitation", "FarmLand", "Ranch");
    RoomDef foreignRoom;
    int foreignOwner;
    BuildingDef foreignBuilding;
    RoomDef roomOfForeignBuilding;

    static final int MIN_X = 40;
    static final int MIN_Y = 70;
    static final int GX = 8;
    static final int GY = 5;

    @BeforeEach
    void setUp() throws Exception {
        Log.setSink(line -> {
            log.add(line);
            System.out.println(line);
        });
        s = new SmoothSaves(Config.fromText("check=on\ncheckEvery=1\nlogEvery=1\npadBytes=65536\n"));
        SmoothSaves.install(s);
        SmoothSaves.testMainThread = Thread.currentThread();
        SmoothSaves.markFault = null;
        SmoothSaves.maxFileSizeOverride = 0;
        Hooks.resetErrors();
        IsoWorld.instance.getSpawnedZombieZone().clear();
        g = world(new Random(7));
    }

    @AfterEach
    void tearDown() {
        SmoothSaves.testMainThread = null;
        SmoothSaves.markFault = null;
        SmoothSaves.maxFileSizeOverride = 0;
        Hooks.resetErrors();
        SmoothSaves.install(null);
        Log.setSink(null);
        GameClient.client = false;
        IsoWorld.instance.getSpawnedZombieZone().clear();
    }

    static void setField(Object o, String name, Object v) throws Exception {
        Field f = IsoMetaGrid.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    /** A synthetic world of GX x GY cells with rooms, buildings (some user-defined) and zones. */
    IsoMetaGrid world(Random rnd) throws Exception {
        return world(rnd, true);
    }

    /** {@code shapes}: also add polyline/polygon/point zones (the game's loader cannot register those without its native clipper). */
    IsoMetaGrid world(Random rnd, boolean shapes) throws Exception {
        IsoMetaGrid grid = new IsoMetaGrid();
        grid.minX = MIN_X;
        grid.minY = MIN_Y;
        grid.maxX = MIN_X + GX - 1;
        grid.maxY = MIN_Y + GY - 1;
        setField(grid, "grid", new IsoMetaCell[GX][GY]);
        setField(grid, "width", GX);
        setField(grid, "height", GY);
        MapFiles mf = new MapFiles("Muldraugh, KY", "/tmp", "/tmp", 0);
        long metaId = 1;
        for (int x = 0; x < GX; x++) {
            for (int y = 0; y < GY; y++) {
                if (x == 3 && y == 2) {
                    continue; // a null cell
                }
                IsoMetaCell cell = new IsoMetaCell(MIN_X + x, MIN_Y + y);
                grid.setCell(x, y, cell);
                if (x == 5 && y == 0) {
                    continue; // a cell without lot data
                }
                cell.info = new LotHeader(MIN_X + x, MIN_Y + y);
                cell.info.mapFiles = mf;
                int cx = (MIN_X + x) * 256;
                int cy = (MIN_Y + y) * 256;
                int nb = rnd.nextInt(8);
                List<BuildingDef> cellBuildings = new ArrayList<>();
                for (int b = 0; b < nb; b++) {
                    BuildingDef def = new BuildingDef();
                    def.metaId = metaId++;
                    def.alarmed = rnd.nextBoolean();
                    def.setKeyId(rnd.nextInt(100_000));
                    def.seen = rnd.nextBoolean();
                    def.hasBeenVisited = rnd.nextBoolean();
                    def.lootRespawnHour = rnd.nextInt(1000) - 1;
                    def.alarmDecay = rnd.nextInt(10_000_000);
                    def.x = cx + rnd.nextInt(200);
                    def.y = cy + rnd.nextInt(200);
                    def.x2 = def.x + 1 + rnd.nextInt(40);
                    def.y2 = def.y + 1 + rnd.nextInt(40);
                    if (rnd.nextInt(10) == 0) {
                        def.setUserDefined(true);
                    }
                    cell.buildings.add(def);
                    cell.buildingByMetaId.put(def.metaId, def);
                    cellBuildings.add(def);
                    buildings.add(def);
                }
                int nr = rnd.nextInt(30);
                for (int r = 0; r < nr; r++) {
                    RoomDef room = new RoomDef(metaId, "room" + r);
                    room.metaId = metaId++;
                    room.explored = rnd.nextBoolean();
                    room.lightsActive = rnd.nextBoolean();
                    room.doneSpawn = rnd.nextBoolean();
                    room.setRoofFixed(rnd.nextBoolean());
                    room.userDefined = rnd.nextInt(10) == 0;
                    room.x = cx + rnd.nextInt(240);
                    room.y = cy + rnd.nextInt(240);
                    room.x2 = room.x + 1 + rnd.nextInt(15);
                    room.y2 = room.y + 1 + rnd.nextInt(15);
                    if (!cellBuildings.isEmpty()) {
                        room.building = cellBuildings.get(rnd.nextInt(cellBuildings.size()));
                    }
                    cell.roomList.add(room);
                    cell.roomByMetaId.put(room.metaId, room);
                    rooms.add(room);
                }
                // Rectangle zones registered like the game does (into the cell's metachunks).
                int nz = 2 + rnd.nextInt(6);
                for (int z = 0; z < nz; z++) {
                    String name = names.get(rnd.nextInt(names.size()));
                    Zone zone = new Zone(name, names.get(rnd.nextInt(names.size())), cx + rnd.nextInt(200),
                            cy + rnd.nextInt(200), rnd.nextInt(3), 1 + rnd.nextInt(50), 1 + rnd.nextInt(50));
                    zone.hourLastSeen = rnd.nextInt(5000);
                    zone.setLastActionTimestamp(rnd.nextInt(100_000));
                    grid.addZone(zone);
                    zones.add(zone);
                }
            }
        }
        // A room stored in cell (1,1) whose bounds lie entirely in cell (2,1).
        IsoMetaCell owner = grid.getCell(1, 1);
        foreignRoom = new RoomDef(999_999, "stray");
        foreignRoom.metaId = 999_999;
        foreignRoom.x = (MIN_X + 2) * 256 + 10;
        foreignRoom.y = (MIN_Y + 1) * 256 + 10;
        foreignRoom.x2 = foreignRoom.x + 5;
        foreignRoom.y2 = foreignRoom.y + 5;
        owner.roomList.add(foreignRoom);
        owner.roomByMetaId.put(foreignRoom.metaId, foreignRoom);
        foreignOwner = 1 * GY + 1;
        // A building stored in cell (1,2) whose bounds lie in cell (2,2), with a room in (2,2):
        // a change made through a room hook must still reach the building's record.
        IsoMetaCell bOwner = grid.getCell(1, 2);
        foreignBuilding = new BuildingDef();
        foreignBuilding.metaId = 888_888;
        foreignBuilding.x = (MIN_X + 2) * 256 + 100;
        foreignBuilding.y = (MIN_Y + 2) * 256 + 100;
        foreignBuilding.x2 = foreignBuilding.x + 20;
        foreignBuilding.y2 = foreignBuilding.y + 20;
        bOwner.buildings.add(foreignBuilding);
        bOwner.buildingByMetaId.put(foreignBuilding.metaId, foreignBuilding);
        roomOfForeignBuilding = new RoomDef(888_889, "lobby");
        roomOfForeignBuilding.metaId = 888_889;
        roomOfForeignBuilding.x = foreignBuilding.x + 2;
        roomOfForeignBuilding.y = foreignBuilding.y + 2;
        roomOfForeignBuilding.x2 = roomOfForeignBuilding.x + 5;
        roomOfForeignBuilding.y2 = roomOfForeignBuilding.y + 5;
        roomOfForeignBuilding.building = foreignBuilding;
        grid.getCell(2, 2).roomList.add(roomOfForeignBuilding);
        grid.getCell(2, 2).roomByMetaId.put(roomOfForeignBuilding.metaId, roomOfForeignBuilding);
        if (!shapes) {
            IsoWorld.instance.getSpawnedZombieZone().put("Prison", new ArrayList<>(List.of(UUID.randomUUID(), UUID.randomUUID())));
            return grid;
        }
        // Polyline and polygon zones (added to the list directly: registering them into metachunks needs the native clipper).
        TIntArrayList pts = new TIntArrayList(new int[]{MIN_X * 256 + 5, MIN_Y * 256 + 5, MIN_X * 256 + 50, MIN_Y * 256 + 60, MIN_X * 256 + 90, MIN_Y * 256 + 10});
        Zone line = new Zone("Nav", "Nav", MIN_X * 256 + 5, MIN_Y * 256 + 5, 0, 90, 60, ZoneGeometryType.Polyline, pts, 3);
        Zone poly = new Zone("Forest", "Forest", MIN_X * 256 + 5, MIN_Y * 256 + 5, 0, 90, 60, ZoneGeometryType.Polygon, pts, 0);
        Zone point = new Zone("Farm", "Farm", MIN_X * 256 + 7, MIN_Y * 256 + 7, 0, 1, 1, ZoneGeometryType.Point, new TIntArrayList(new int[]{MIN_X * 256 + 7, MIN_Y * 256 + 7}), 0);
        Zone nullName = new Zone(null, "TownZone", MIN_X * 256 + 30, MIN_Y * 256 + 30, 0, 5, 5);
        for (Zone z : List.of(line, poly, point, nullName)) {
            grid.zones.add(z);
            zones.add(z);
        }
        IsoWorld.instance.getSpawnedZombieZone().put("Prison", new ArrayList<>(List.of(UUID.randomUUID(), UUID.randomUUID())));
        IsoWorld.instance.getSpawnedZombieZone().put("Ranch", new ArrayList<>(List.of(UUID.randomUUID())));
        return grid;
    }

    Path metaPath() {
        return dir.resolve("map_meta.bin");
    }

    Path zonePath() {
        return dir.resolve("map_zone.bin");
    }

    /** One hot save the way ChunkSaveWorker drives it (only the two files we handle). */
    void hotSave() {
        Hooks.saveToBufferMapEnter();
        assertTrue(Hooks.saveToSaveBufferMap(g, metaPath().toString()), "meta handled");
        assertTrue(Hooks.saveToSaveBufferMap(g, zonePath().toString()), "zones handled");
        Hooks.saveToBufferMapExit();
    }

    byte[] vanillaMeta() {
        ByteBuffer b = ByteBuffer.allocate(1 << 22);
        g.save(b);
        return Arrays.copyOf(b.array(), b.position());
    }

    byte[] vanillaZones() {
        ByteBuffer b = ByteBuffer.allocate(1 << 22);
        g.saveZone(b);
        return Arrays.copyOf(b.array(), b.position());
    }

    void assertFilesMatchTheGame() throws IOException {
        byte[] want = vanillaMeta();
        byte[] file = Files.readAllBytes(metaPath());
        assertArrayEquals(want, Arrays.copyOf(file, want.length), "map_meta.bin data equals IsoMetaGrid.save");
        for (int i = want.length; i < file.length; i++) {
            assertEquals(0, file[i], "meta padding");
        }
        byte[] wz = vanillaZones();
        byte[] fz = Files.readAllBytes(zonePath());
        int len = (int) s.zones.file().dataLength();
        ZoneFormat.Comparison c = ZoneFormat.compareNormalized(ByteBuffer.wrap(fz), len, ByteBuffer.wrap(wz), wz.length, 5);
        assertTrue(c.equal(), "map_zone.bin normalized-equal to IsoMetaGrid.saveZone: " + c.summary() + " " + c.diffs());
        for (int i = len; i < fz.length; i++) {
            assertEquals(0, fz[i], "zone padding");
        }
    }

    @Test
    void ourCellWriterMatchesTheGamesSavePartOnRandomWorlds() throws Exception {
        for (int seed = 0; seed < 25; seed++) {
            rooms.clear();
            buildings.clear();
            zones.clear();
            IsoMetaGrid w = world(new Random(seed));
            GameMetaSource src = new GameMetaSource(w);
            ByteBuffer ours = ByteBuffer.allocate(1 << 22);
            com.fulcrologic.smoothsaves.core.MetaFormat.writeFull(src, 253, ours, new int[GX * GY + 1]);
            ByteBuffer theirs = ByteBuffer.allocate(1 << 22);
            w.save(theirs);
            assertEquals(theirs.position(), ours.position(), "seed " + seed);
            assertEquals(theirs.flip(), ours.flip(), "seed " + seed);
        }
    }

    @Test
    void hotSavesTrackHookedAreaAndAppendedChangesAndMatchTheGame() throws Exception {
        hotSave();
        assertEquals(MetaEngine.Kind.FULL, s.lastMetaResult().kind);
        assertEquals(ZoneEngine.Kind.FULL, s.lastZonesResult().kind);
        assertFilesMatchTheGame();
        assertNotNull(s.owners());
        assertEquals(foreignOwner, s.owners().get(foreignRoom), "the stray room is indexed to the cell that stores it");

        Random rnd = new Random(99);
        for (int iter = 0; iter < 40; iter++) {
            // Setter hooks (what the inlined advice does after each setter).
            for (int k = 0; k < 5; k++) {
                RoomDef r = rooms.get(rnd.nextInt(rooms.size()));
                r.setExplored(!r.explored);
                Hooks.room(r, Hooks.ROOM_SET_EXPLORED);
                BuildingDef b = buildings.get(rnd.nextInt(buildings.size()));
                b.setAlarmed(!b.alarmed);
                Hooks.building(b, Hooks.BUILDING_SET_ALARMED);
                b.setKeyId(rnd.nextInt());
                Hooks.building(b, Hooks.BUILDING_SET_KEY_ID);
                Zone z = zones.get(rnd.nextInt(zones.size()));
                z.setLastActionTimestamp(rnd.nextInt());
                Hooks.zone(z, Hooks.ZONE_LAST_ACTION);
                Zone z2 = zones.get(rnd.nextInt(zones.size()));
                z2.setName(names.get(rnd.nextInt(names.size())));
                Hooks.zone(z2, Hooks.ZONE_NAMES);
            }
            // The stray room changes through a method hook: found through the owner index.
            foreignRoom.setRoofFixed(!foreignRoom.isRoofFixed());
            Hooks.room(foreignRoom, Hooks.ROOM_SET_ROOF_FIXED);
            // Field writes without a hook, inside the loaded area (visibility code, vehicle stories).
            int ax = rnd.nextInt(GX);
            int ay = rnd.nextInt(GY);
            int tx = (MIN_X + ax) * 256 + 50;
            int ty = (MIN_Y + ay) * 256 + 50;
            s.chunkMapUpdated(tx, ty, tx + 152, ty + 152, this);
            for (RoomDef r : rooms) {
                if (r.x >= tx && r.x < tx + 152 && r.y >= ty && r.y < ty + 152) {
                    r.lightsActive = !r.lightsActive;
                    r.doneSpawn = true;
                }
            }
            for (Zone z : zones) {
                if (z.isRectangle() && z.x >= tx && z.x < tx + 152 && z.y >= ty && z.y < ty + 152) {
                    z.hourLastSeen = 10_000 + iter;
                }
            }
            // An appended zone with existing strings.
            if (iter % 5 == 0) {
                Zone nz = new Zone(names.get(rnd.nextInt(names.size())), "Forest", tx, ty, 0, 3, 3);
                g.addZone(nz);
                zones.add(nz);
            }
            hotSave();
            MetaEngine.Result mr = s.lastMetaResult();
            ZoneEngine.Result zr = s.lastZonesResult();
            assertEquals(MetaEngine.Kind.INCREMENTAL, mr.kind, "iteration " + iter + ": " + mr);
            assertEquals(ZoneEngine.Kind.INCREMENTAL, zr.kind, "iteration " + iter + ": " + zr);
            assertEquals("ok", mr.check, "meta check, iteration " + iter);
            assertEquals("ok", zr.check, "zone check, iteration " + iter);
            assertFilesMatchTheGame();
        }
        assertTrue(log.stream().anyMatch(l -> l.contains("save #41 ") && l.contains("check=meta ok")), "per-save log line");
    }

    @Test
    void anUnhookedChangeOutsideTheAreaIsCaughtByCheckModeAndHealed() throws Exception {
        hotSave();
        RoomDef far = rooms.getLast();
        far.lightsActive = !far.lightsActive; // a direct field write nobody marks
        hotSave();
        MetaEngine.Result mr = s.lastMetaResult();
        assertTrue(mr.check.startsWith("DIFF"), mr.check);
        assertTrue(log.stream().anyMatch(l -> l.contains("[NOT marked]")), "diff line says it was not marked");
        assertFilesMatchTheGame();
        hotSave();
        assertEquals("ok", s.lastMetaResult().check);
    }

    @Test
    void theGamesFullSaveClosesTheMappingsAndTheNextHotSaveRewrites() throws Exception {
        hotSave();
        Hooks.fullSaveEnter();
        assertFalse(s.meta.isMapped(metaPath().toAbsolutePath().normalize()));
        // What IsoMetaGrid.save() then does: FileOutputStream on the same paths.
        try (BufferedOutputStream o = new BufferedOutputStream(new FileOutputStream(metaPath().toFile()))) {
            o.write(vanillaMeta());
        }
        try (BufferedOutputStream o = new BufferedOutputStream(new FileOutputStream(zonePath().toFile()))) {
            o.write(vanillaZones());
        }
        hotSave();
        assertEquals(MetaEngine.Kind.FULL, s.lastMetaResult().kind);
        assertEquals(ZoneEngine.Kind.FULL, s.lastZonesResult().kind);
        assertFilesMatchTheGame();
        // Removal through the game API: the hook flags it, the next zone save is full.
        g.removeZone(zones.get(3));
        Hooks.zoneRemoved();
        hotSave();
        assertEquals(ZoneEngine.Kind.FULL, s.lastZonesResult().kind);
        assertEquals("zone removed", s.lastZonesResult().fullReason);
        assertFilesMatchTheGame();
        // World unload.
        Hooks.worldDisposed();
        assertFalse(s.zones.isMapped(zonePath().toAbsolutePath().normalize()));
    }

    @Test
    void multiplayerAndNonMainThreadsLeaveTheSaveToTheGame() throws Exception {
        GameClient.client = true;
        assertFalse(Hooks.saveToSaveBufferMap(g, metaPath().toString()));
        GameClient.client = false;
        boolean[] result = new boolean[1];
        Thread t = new Thread(() -> result[0] = Hooks.saveToSaveBufferMap(g, metaPath().toString()));
        t.start();
        t.join();
        assertFalse(result[0]);
        assertFalse(Files.exists(metaPath()));
        assertTrue(log.stream().anyMatch(l -> l.contains("not on the main thread")));
        // Other files are never ours.
        assertFalse(Hooks.saveToSaveBufferMap(g, dir.resolve("map_animals.bin").toString()));
    }

    @Test
    void fastWriterThroughARealPooledBufferMatchesTheGamesLoop() throws Exception {
        SaveBufferMap map = new SaveBufferMap();
        Random rnd = new Random(5);
        for (int size : new int[]{0, 1, 1000, 300_000}) {
            byte[] data = new byte[size];
            rnd.nextBytes(data);
            ByteBufferPooledObject buf = map.allocate(size);
            buf.put(data);
            Path ours = dir.resolve("gametime-" + size + ".bin");
            assertTrue(Hooks.writeBufferToDisk(ours.toString(), buf));
            byte[] loop = new byte[buf.capacity()];
            for (int i = 0; i < buf.capacity(); i++) {
                loop[i] = buf.get(i); // ChunkSaveWorker.writeBufferToDisk's loop
            }
            assertArrayEquals(loop, Files.readAllBytes(ours), "size " + size);
        }
        map.clear();
        // Writing one of our mapped files through this path closes the mapping first.
        hotSave();
        assertTrue(s.meta.isMapped(metaPath().toAbsolutePath().normalize()));
        ByteBufferPooledObject b = map.allocate(10);
        b.put(new byte[10]);
        assertTrue(Hooks.writeBufferToDisk(metaPath().toString(), b));
        assertFalse(s.meta.isMapped(metaPath().toAbsolutePath().normalize()));
        hotSave();
        assertEquals(MetaEngine.Kind.FULL, s.lastMetaResult().kind);
        assertTrue(s.lastMetaResult().fullReason.contains("first save") || s.lastMetaResult().fullReason.contains("file"));
        assertFilesMatchTheGame();
    }

    /** A 152-square loaded area inside cell (cx, cy) of the grid. Returns {x1, y1, x2, y2} (x2/y2 exclusive). */
    static int[] areaIn(int cx, int cy) {
        int tx = (MIN_X + cx) * 256 + 40;
        int ty = (MIN_Y + cy) * 256 + 40;
        return new int[]{tx, ty, tx + 152, ty + 152};
    }

    /** Field writes no hook sees (visibility code, light switches on load, vehicle stories) inside the rectangle. */
    int unhookedChangesIn(int[] a, int stamp) {
        int n = 0;
        for (RoomDef r : rooms) {
            if (!r.userDefined && r.x >= a[0] && r.x < a[2] && r.y >= a[1] && r.y < a[3]) {
                r.lightsActive = !r.lightsActive;
                r.explored = true;
                n++;
            }
        }
        for (Zone z : zones) {
            if (z.isRectangle() && z.x >= a[0] && z.x < a[2] && z.y >= a[1] && z.y < a[3]) {
                z.hourLastSeen = 50_000 + stamp;
                n++;
            }
        }
        return n;
    }

    void assertChecksOk(String where) {
        assertEquals("ok", s.lastMetaResult().check, where + " meta");
        assertEquals("ok", s.lastZonesResult().check, where + " zones");
    }

    @Test
    void whileThePlayerStandsStillTheLoadedAreaIsSavedEverySave() throws Exception {
        int[] a = areaIn(2, 1);
        s.chunkMapUpdated(a[0], a[1], a[2], a[3], this);
        hotSave();
        int changed = 0;
        for (int i = 0; i < 6; i++) {
            changed += unhookedChangesIn(a, i);
            hotSave(); // the area did not move: only the per-save re-mark covers these writes
            assertEquals(MetaEngine.Kind.INCREMENTAL, s.lastMetaResult().kind);
            assertChecksOk("save " + i);
            assertFilesMatchTheGame();
        }
        assertTrue(changed > 6, "the area contained rooms and zones to change: " + changed);
    }

    @Test
    void theMetaMarginCoversRecordsInTheNeighbouringCells() throws Exception {
        int[] a = areaIn(2, 1); // well inside cell (2,1): the area itself touches no other cell
        s.chunkMapUpdated(a[0], a[1], a[2], a[3], this);
        hotSave();
        int changed = 0;
        for (RoomDef r : rooms) {
            int cx = Math.floorDiv(r.x, 256) - MIN_X;
            int cy = Math.floorDiv(r.y, 256) - MIN_Y;
            boolean neighbour = Math.abs(cx - 2) <= 1 && Math.abs(cy - 1) <= 1 && !(cx == 2 && cy == 1);
            if (neighbour && !r.userDefined) {
                r.doneSpawn = !r.doneSpawn; // unhooked, outside the area, record in a neighbouring cell
                changed++;
            }
        }
        assertTrue(changed > 0);
        hotSave();
        assertEquals("ok", s.lastMetaResult().check);
        assertFilesMatchTheGame();
    }

    @Test
    void changesInTheAreaThePlayerLeftAreSaved() throws Exception {
        int[] before = areaIn(1, 1);
        s.chunkMapUpdated(before[0], before[1], before[2], before[3], this);
        hotSave();
        int changed = unhookedChangesIn(before, 1);
        assertTrue(changed > 0);
        int[] after = areaIn(6, 3); // far away: its area and margin do not include cell (1,1)
        s.chunkMapUpdated(after[0], after[1], after[2], after[3], this);
        hotSave();
        assertChecksOk("after moving");
        assertFilesMatchTheGame();
    }

    @Test
    void aBuildingReachableOnlyThroughTheOwnerIndexIsSavedFromARoomHook() throws Exception {
        hotSave();
        // doAlarm(room): writes room.building.alarmed directly; the hook only sees the room.
        foreignBuilding.alarmed = !foreignBuilding.alarmed;
        Hooks.room(roomOfForeignBuilding, Hooks.ALARM);
        hotSave();
        assertEquals("ok", s.lastMetaResult().check);
        assertFilesMatchTheGame();
    }

    @Test
    void aFailingMarkingHookForcesAFullWriteOfItsFile() throws Exception {
        hotSave();
        SmoothSaves.markFault = () -> {
            throw new IllegalStateException("injected marking failure");
        };
        RoomDef r = rooms.get(3);
        r.setExplored(!r.explored);
        Hooks.room(r, Hooks.ROOM_SET_EXPLORED); // the mark is lost
        SmoothSaves.markFault = null;
        hotSave();
        assertEquals(MetaEngine.Kind.FULL, s.lastMetaResult().kind);
        assertTrue(s.lastMetaResult().fullReason.contains("marking hook error"), s.lastMetaResult().fullReason);
        assertEquals(ZoneEngine.Kind.INCREMENTAL, s.lastZonesResult().kind, "the other file is unaffected");
        assertFilesMatchTheGame();

        SmoothSaves.markFault = () -> {
            throw new IllegalStateException("injected marking failure");
        };
        Zone z = zones.get(2);
        z.setLastActionTimestamp(z.getLastActionTimestamp() + 1);
        Hooks.zone(z, Hooks.ZONE_LAST_ACTION);
        SmoothSaves.markFault = null;
        hotSave();
        assertEquals(ZoneEngine.Kind.FULL, s.lastZonesResult().kind);
        assertTrue(s.lastZonesResult().fullReason.contains("marking hook error"));
        assertEquals(MetaEngine.Kind.INCREMENTAL, s.lastMetaResult().kind);
        assertFilesMatchTheGame();
        assertTrue(log.stream().anyMatch(l -> l.contains("the next save of the affected file is a full write")));
    }

    @Test
    void hooksThatKeepFailingHandTheirFileBackToTheGame() throws Exception {
        hotSave();
        SmoothSaves.markFault = () -> {
            throw new IllegalStateException("injected marking failure");
        };
        RoomDef r = rooms.get(4);
        for (int i = 0; i < Hooks.ERROR_CAP; i++) {
            Hooks.room(r, Hooks.ROOM_SET_EXPLORED);
        }
        SmoothSaves.markFault = null;
        assertTrue(log.stream().anyMatch(l -> l.contains("failed " + Hooks.ERROR_CAP + " times")));
        Hooks.saveToBufferMapEnter();
        assertFalse(Hooks.saveToSaveBufferMap(g, metaPath().toString()), "map_meta.bin: the game saves it");
        assertTrue(Hooks.saveToSaveBufferMap(g, zonePath().toString()), "map_zone.bin hooks did not fail");
        Hooks.saveToBufferMapExit();
        assertFalse(Hooks.saveToSaveBufferMap(g, metaPath().toString()), "for the rest of the session");
        assertTrue(s.meta.disabledReason().contains("marking hooks failed"));
    }

    @Test
    void whenCheckModeCannotHealTheGameSavesTheFileInTheSameSave() throws Exception {
        hotSave();
        // A structure change nobody marks (a room added to a cell far from any area), and a read
        // limit that the corrected, longer file would exceed: the heal must fail.
        RoomDef added = new RoomDef(777_777, "added");
        added.metaId = 777_777;
        g.getCell(6, 4).roomList.add(added);
        SmoothSaves.maxFileSizeOverride = s.meta.file().dataLength();
        Hooks.saveToBufferMapEnter();
        assertFalse(Hooks.saveToSaveBufferMap(g, metaPath().toString()), "known-wrong bytes: the game must save this file now");
        Hooks.saveToBufferMapExit();
        assertTrue(s.lastMetaResult().healFailed);
        assertTrue(log.stream().anyMatch(l -> l.contains("map_meta.bin: the game saves this file instead")));
        assertFalse(s.meta.isMapped(metaPath().toAbsolutePath().normalize()));
    }

    @Test
    void whenCheckModeCannotHealAZoneDifferenceTheGameSavesTheZoneFileInTheSameSave() throws Exception {
        hotSave();
        // A zone record that grows without any mark (two more polyline points), and a read limit
        // that the corrected, longer file would exceed: check finds the difference, the heal fails.
        Zone line = zones.stream().filter(Zone::isPolyline).findFirst().orElseThrow();
        line.points.add(MIN_X * 256 + 120);
        line.points.add(MIN_Y * 256 + 30);
        SmoothSaves.maxFileSizeOverride = s.zones.file().dataLength();
        Hooks.saveToBufferMapEnter();
        assertFalse(Hooks.saveToSaveBufferMap(g, zonePath().toString()), "known-wrong bytes: the game must save this file now");
        Hooks.saveToBufferMapExit();
        assertTrue(s.lastZonesResult().check.startsWith("DIFF"), s.lastZonesResult().check);
        assertTrue(s.lastZonesResult().healFailed);
        assertTrue(log.stream().anyMatch(l -> l.contains("map_zone.bin: the game saves this file instead")));
        assertFalse(s.zones.isMapped(zonePath().toAbsolutePath().normalize()));
        assertTrue(s.zones.disabledReason() != null, "read-buffer limit: the game keeps this file for the session");
    }

    @Test
    void theGamesOwnLoadersReadOurFilesIncludingPaddingAndUnusedStrings() throws Exception {
        rooms.clear();
        buildings.clear();
        zones.clear();
        IsoWorld.instance.getSpawnedZombieZone().clear();
        g = world(new Random(11), false);
        hotSave();
        Random rnd = new Random(12);
        for (int i = 0; i < 10; i++) {
            RoomDef r = rooms.get(rnd.nextInt(rooms.size()));
            r.setExplored(!r.explored);
            Hooks.room(r, Hooks.ROOM_SET_EXPLORED);
            BuildingDef b = buildings.get(rnd.nextInt(buildings.size()));
            b.setKeyId(rnd.nextInt(1000));
            Hooks.building(b, Hooks.BUILDING_SET_KEY_ID);
            Zone z = zones.get(rnd.nextInt(zones.size()));
            z.setName(String.valueOf(rnd.nextInt(30))); // a catch count: a seeded string
            Hooks.zone(z, Hooks.ZONE_NAMES);
            Zone added = new Zone("0", "Fishing", z.x, z.y, 0, 4, 4);
            g.addZone(added);
            zones.add(added);
            hotSave();
            assertEquals(ZoneEngine.Kind.INCREMENTAL, s.lastZonesResult().kind);
        }
        assertTrue(s.zones.table().size() > 1000, "the table carries the seeded strings");
        byte[] metaFile = Files.readAllBytes(metaPath());
        byte[] zoneFile = Files.readAllBytes(zonePath());
        assertTrue(metaFile.length > s.meta.file().dataLength(), "with trailing padding");
        byte[] wantMeta = vanillaMeta();
        byte[] wantZones = vanillaZones();

        // A fresh copy of the world in its original state, loaded by the game's own code.
        List<Zone> keep = new ArrayList<>(zones);
        IsoMetaGrid fresh = world(new Random(11), false);
        // StashSystem.load would initialise itself from Lua (absent here); mark it initialised.
        Field stashes = zombie.core.stash.StashSystem.class.getDeclaredField("possibleStashes");
        stashes.setAccessible(true);
        if (stashes.get(null) == null) {
            stashes.set(null, new ArrayList<>());
        }
        fresh.load(ByteBuffer.wrap(metaFile));
        fresh.loadZone(ByteBuffer.wrap(zoneFile), -1);
        ByteBuffer m2 = ByteBuffer.allocate(1 << 22);
        fresh.save(m2);
        assertArrayEquals(wantMeta, Arrays.copyOf(m2.array(), m2.position()), "IsoMetaGrid.load restored every flag");
        ByteBuffer z2 = ByteBuffer.allocate(1 << 22);
        fresh.saveZone(z2);
        ZoneFormat.Comparison c = ZoneFormat.compareNormalized(ByteBuffer.wrap(wantZones), wantZones.length, z2, z2.position(), 5);
        assertTrue(c.equal(), "IsoMetaGrid.loadZone restored every zone: " + c.summary() + " " + c.diffs());
        assertEquals(keep.size(), fresh.zones.size());
    }

    @Test
    void ourWritesAreFlushedOnTheStreamerThreadAfterAHotSave() throws Exception {
        hotSave();
        SaveBufferMap map = new SaveBufferMap();
        ByteBufferPooledObject b = map.allocate(4);
        b.put(new byte[]{1, 2, 3, 4});
        long forcedBefore = com.fulcrologic.smoothsaves.core.SaveFile.FORCED.get();
        assertTrue(Hooks.writeBufferToDisk(dir.resolve("gametime.bin").toString(), b));
        assertTrue(s.flushStats().startsWith("1 flushes"), s.flushStats());
        assertEquals(2, com.fulcrologic.smoothsaves.core.SaveFile.FORCED.get() - forcedBefore, "both files flushed");
        assertTrue(Hooks.writeBufferToDisk(dir.resolve("gametime.bin").toString(), b));
        assertTrue(s.flushStats().startsWith("1 flushes"), "only once per hot save: " + s.flushStats());
        map.clear();
    }

    @Test
    void positionalWritesWorkEndToEnd() throws Exception {
        s = new SmoothSaves(Config.fromText("check=on\ncheckEvery=1\nlogEvery=1\npadBytes=65536\nmapping=off\n"));
        SmoothSaves.install(s);
        assertEquals("positional", s.files.name());
        hotSave();
        Random rnd = new Random(3);
        for (int i = 0; i < 10; i++) {
            RoomDef r = rooms.get(rnd.nextInt(rooms.size()));
            r.setExplored(!r.explored);
            Hooks.room(r, Hooks.ROOM_SET_EXPLORED);
            Zone z = zones.get(rnd.nextInt(zones.size()));
            z.setLastActionTimestamp(rnd.nextInt());
            Hooks.zone(z, Hooks.ZONE_LAST_ACTION);
            hotSave();
            assertEquals(MetaEngine.Kind.INCREMENTAL, s.lastMetaResult().kind);
            assertChecksOk("positional save " + i);
            assertFilesMatchTheGame();
        }
        // The game's full save rewrites both files; with nothing held open this works on any OS.
        Hooks.fullSaveEnter();
        try (BufferedOutputStream o = new BufferedOutputStream(new FileOutputStream(metaPath().toFile()))) {
            o.write(vanillaMeta());
        }
        hotSave();
        assertEquals(MetaEngine.Kind.FULL, s.lastMetaResult().kind);
        assertFilesMatchTheGame();
    }

    @Test
    void mainReportsEveryPatchTargetPresent() {
        Main.main(new String[0]);
        assertTrue(log.stream().anyMatch(l -> l.contains(Main.PATCHES.length + " patch targets present in this game build")),
                String.join("\n", log));
    }
}
