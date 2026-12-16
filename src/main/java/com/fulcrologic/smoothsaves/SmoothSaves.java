package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.Config;
import com.fulcrologic.smoothsaves.core.DirtyCells;
import com.fulcrologic.smoothsaves.core.FastWriter;
import com.fulcrologic.smoothsaves.core.IdentityIntMap;
import com.fulcrologic.smoothsaves.core.Log;
import com.fulcrologic.smoothsaves.core.MetaEngine;
import com.fulcrologic.smoothsaves.core.MetaFormat;
import com.fulcrologic.smoothsaves.core.SaveFile;
import com.fulcrologic.smoothsaves.core.Scratch;
import com.fulcrologic.smoothsaves.core.ZoneEngine;
import com.fulcrologic.smoothsaves.core.ZoneFormat;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import zombie.MainThread;
import zombie.core.Core;
import zombie.iso.BuildingDef;
import zombie.iso.IsoChunk;
import zombie.iso.IsoGridSquare;
import zombie.iso.IsoMetaCell;
import zombie.iso.IsoMetaChunk;
import zombie.iso.IsoMetaGrid;
import zombie.iso.IsoWorld;
import zombie.iso.RoomDef;
import zombie.iso.SliceY;
import zombie.iso.areas.IsoRoom;
import zombie.network.GameClient;
import zombie.network.GameServer;
import zombie.util.ByteBufferPooledObject;

/**
 * The mod's state and the logic behind every hook. Hooks call in through {@link Hooks}, which
 * catches everything; methods here may throw.
 *
 * <p>Threading: saves, full-save notifications and mapping invalidation run under {@link #lock};
 * dirty marking is lock-free (or uses the dirty set's own short lock) and may come from any thread.
 */
public final class SmoothSaves {
    public static final String VERSION = "0.1.0";
    static final int MAX_CONSECUTIVE_FAILURES = 3;

    private static volatile SmoothSaves instance;

    static SmoothSaves get() {
        SmoothSaves s = instance;
        if (s == null) {
            synchronized (SmoothSaves.class) {
                s = instance;
                if (s == null) {
                    Path cfg = Path.of(System.getProperty("user.home"), "Zomboid", "smoothsaves.properties");
                    s = new SmoothSaves(Config.loadOrCreate(cfg));
                    instance = s;
                }
            }
        }
        return s;
    }

    final Config cfg;
    final Object lock = new Object();
    final Scratch scratch = new Scratch();
    final MetaEngine meta;
    final ZoneEngine zones;
    final AreaTracker area = new AreaTracker();

    /** Cells under (or passed through by) the loaded area since the last save, for the zone fallback. */
    private volatile DirtyCells zoneArea;
    /** Rooms/buildings whose bounds do not overlap the cell whose record holds them -> that cell's index. */
    private volatile IdentityIntMap owners;
    private volatile int ownersGridY;

    private long saveStart;
    private MetaEngine.Result lastMeta;
    private ZoneEngine.Result lastZones;
    private String metaVanillaReason;
    private String zonesVanillaReason;
    private long saves;
    private long metaIncrementals;
    private long zoneIncrementals;
    private int metaFailures;
    private int zoneFailures;
    private boolean warnedThread;
    private boolean warnedMultiplayer;
    private long fastWrites;
    private long fastWriteFailures;
    private long fastWriteNanos;
    private long fastWriteBytes;
    private final long[] hookCalls = new long[Hooks.NAMES.length];

    /** Which files a hook concerns, for error handling. */
    static final int META = 1;
    static final int ZONES = 2;

    final SaveFile.Factory files;
    private volatile boolean metaDisableRequested;
    private volatile boolean zonesDisableRequested;
    private volatile boolean flushPending;
    private long flushes;
    private long flushNanos;

    /** Tests: run at the start of every marking method (to inject failures). */
    static volatile Runnable markFault;
    /** Tests: replaces the game's read-buffer size (0 = use SliceY.SliceBuffer). */
    static volatile long maxFileSizeOverride;

    SmoothSaves(Config cfg) {
        this(cfg, SaveFile.forPlatform(cfg.mapping, System.getProperty("os.name")));
    }

    SmoothSaves(Config cfg, SaveFile.Factory files) {
        this.cfg = cfg;
        this.files = files;
        this.meta = new MetaEngine(cfg.padBytes, 0, scratch, files);
        this.zones = new ZoneEngine(cfg.padBytes, 0, scratch, files);
    }

    /**
     * A marking hook threw: the change it was marking may be lost, so the next save of the
     * affected file(s) is a full write (any thread).
     */
    void markingFailed(int which, String where) {
        if ((which & META) != 0) {
            meta.requestFull("marking hook error (" + where + ")");
        }
        if ((which & ZONES) != 0) {
            zones.requestFull("marking hook error (" + where + ")");
        }
    }

    /**
     * Marking hooks keep failing: stop saving the affected file(s) incrementally for the session;
     * the game saves them (applied at the next save, on the save thread).
     */
    void markingBroken(int which) {
        if ((which & META) != 0) {
            metaDisableRequested = true;
        }
        if ((which & ZONES) != 0) {
            zonesDisableRequested = true;
        }
    }

    void startupLog() {
        Log.info("Smooth Saves " + VERSION + " loaded; config: " + cfg + "; files: " + files.name());
        for (String p : cfg.problems()) {
            Log.warn("config: " + p);
        }
        if (cfg.check) {
            Log.warn("check mode is ON: every " + (cfg.checkEvery == 1 ? "" : cfg.checkEvery + "th ")
                    + "incremental save is verified against the game's full serialization, which costs about as much as a "
                    + "vanilla save, so saves are NOT faster while it is on. Set check=off in ~/Zomboid/smoothsaves.properties once "
                    + "the log shows check=...ok for a while.");
        }
    }

    void countHook(int id) {
        hookCalls[id]++;
    }

    String hookSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hookCalls.length; i++) {
            if (hookCalls[i] > 0) {
                if (!sb.isEmpty()) {
                    sb.append(", ");
                }
                sb.append(Hooks.NAMES[i]).append('=').append(hookCalls[i]);
            }
        }
        return sb.isEmpty() ? "none yet" : sb.toString();
    }

    static boolean multiplayer() {
        return GameClient.client || GameServer.server;
    }

    /** Tests (no game main loop) name the thread that stands in for the main thread. */
    static volatile Thread testMainThread;

    static boolean onMainThread() {
        Thread t = testMainThread;
        if (t != null) {
            return Thread.currentThread() == t;
        }
        Thread main = MainThread.mainThread;
        return main != null && Thread.currentThread() == main;
    }

    /** Tests install an instance with their own configuration (never touching ~/Zomboid). */
    static void install(SmoothSaves s) {
        synchronized (SmoothSaves.class) {
            instance = s;
        }
    }

    private static long maxFileSize() {
        long o = maxFileSizeOverride;
        if (o > 0) {
            return o;
        }
        try {
            ByteBuffer b = SliceY.SliceBuffer;
            return b == null ? 0 : b.capacity();
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ hot save

    void saveToBufferMapEnter() {
        saveStart = System.nanoTime();
        lastMeta = null;
        lastZones = null;
        metaVanillaReason = null;
        zonesVanillaReason = null;
    }

    void saveToBufferMapExit() {
        if (saveStart == 0) {
            return;
        }
        long total = System.nanoTime() - saveStart;
        saveStart = 0;
        saves++;
        boolean problem = (lastMeta != null && lastMeta.check != null && !lastMeta.check.equals("ok"))
                || (lastZones != null && lastZones.check != null && !lastZones.check.equals("ok"));
        boolean full = (lastMeta != null && lastMeta.kind == MetaEngine.Kind.FULL)
                || (lastZones != null && lastZones.kind == ZoneEngine.Kind.FULL);
        if (full && !cfg.check) {
            // Without check mode the large buffers are only needed for the next full write: let them go.
            synchronized (lock) {
                scratch.release();
            }
        }
        if (problem || (cfg.logEvery > 0 && saves % cfg.logEvery == 0)) {
            Log.info("save #" + saves + " metagrid=" + Log.ms(total) + " meta=" + describe(lastMeta, metaVanillaReason)
                    + " zones=" + describe(lastZones, zonesVanillaReason) + checkText());
        }
    }

    private String describe(MetaEngine.Result r, String vanilla) {
        if (r == null) {
            return vanilla != null ? "vanilla(" + vanilla + ")" : "vanilla";
        }
        return switch (r.kind) {
            case INCREMENTAL -> Log.ms(r.nanos) + "(" + r.cellsWritten + " cells," + Log.bytes(r.bytesWritten) + ")";
            case FULL -> "FULL " + Log.ms(r.nanos) + "(" + r.fullReason + "," + Log.bytes(r.bytesWritten) + ")";
            case DISABLED -> "vanilla(disabled: " + r.fullReason + ")";
        };
    }

    private String describe(ZoneEngine.Result r, String vanilla) {
        if (r == null) {
            return vanilla != null ? "vanilla(" + vanilla + ")" : "vanilla";
        }
        return switch (r.kind) {
            case INCREMENTAL -> Log.ms(r.nanos) + "(" + r.zonesWritten + " zones," + r.zonesAppended + " appended,"
                    + Log.bytes(r.bytesWritten) + ")";
            case FULL -> "FULL " + Log.ms(r.nanos) + "(" + r.fullReason + "," + Log.bytes(r.bytesWritten) + ")";
            case DISABLED -> "vanilla(disabled: " + r.fullReason + ")";
        };
    }

    private String checkText() {
        String m = lastMeta != null && lastMeta.check != null ? "meta " + lastMeta.check + "(" + Log.ms(lastMeta.checkNanos) + ")" : null;
        String z = lastZones != null && lastZones.check != null ? "zones " + lastZones.check + "(" + Log.ms(lastZones.checkNanos) + ")" : null;
        if (m == null && z == null) {
            return "";
        }
        return " check=" + (m == null ? "" : m) + (m != null && z != null ? " " : "") + (z == null ? "" : z);
    }

    /** OnEnter of IsoMetaGrid.saveToSaveBufferMap: true = we saved this file, skip the game's code. */
    boolean saveToSaveBufferMap(IsoMetaGrid grid, String fileName) {
        if (fileName == null || grid == null) {
            return false;
        }
        boolean isMeta = fileName.endsWith("map_meta.bin");
        boolean isZone = fileName.endsWith("map_zone.bin");
        if (!isMeta && !isZone) {
            return false;
        }
        if (isMeta ? !cfg.meta : !cfg.zones) {
            return false;
        }
        if (multiplayer()) {
            if (!warnedMultiplayer) {
                warnedMultiplayer = true;
                Log.info("multiplayer: inactive, the game saves as usual");
            }
            return false;
        }
        if (!onMainThread()) {
            if (!warnedThread) {
                warnedThread = true;
                Log.warn("hot save of " + fileName + " not on the main thread (" + Thread.currentThread().getName()
                        + "); letting the game save it");
            }
            setVanilla(isMeta, "not on main thread");
            return false;
        }
        Path p = Path.of(fileName).toAbsolutePath().normalize();
        synchronized (lock) {
            try {
                return isMeta ? saveMeta(grid, p) : saveZones(grid, p);
            } catch (Throwable t) {
                return failed(isMeta, t);
            }
        }
    }

    private void setVanilla(boolean isMeta, String why) {
        if (isMeta) {
            metaVanillaReason = why;
        } else {
            zonesVanillaReason = why;
        }
    }

    private boolean failed(boolean isMeta, Throwable t) {
        String file = isMeta ? "map_meta.bin" : "map_zone.bin";
        int n;
        if (isMeta) {
            meta.invalidate();
            n = ++metaFailures;
        } else {
            zones.invalidate();
            n = ++zoneFailures;
        }
        Log.warn(file + ": error, the game saves this file instead (" + n + " in a row)", t);
        setVanilla(isMeta, "error: " + t);
        if (n >= MAX_CONSECUTIVE_FAILURES) {
            if (isMeta) {
                meta.disable(n + " consecutive errors, last: " + t);
            } else {
                zones.disable(n + " consecutive errors, last: " + t);
            }
            Log.warn(file + ": disabled for this session after " + n + " consecutive errors");
        }
        return false;
    }

    /** Grid geometry for the zone-area set; recreated when the world changes. */
    private void ensureGeometry(IsoMetaGrid grid) {
        DirtyCells za = zoneArea;
        int gx = grid.gridX();
        int gy = grid.gridY();
        if (za == null || za.gridX() != gx || za.gridY() != gy || zoneAreaMinX != grid.minX || zoneAreaMinY != grid.minY) {
            zoneArea = new DirtyCells(grid.minX, grid.minY, gx, gy);
            zoneAreaMinX = grid.minX;
            zoneAreaMinY = grid.minY;
        }
    }

    private int zoneAreaMinX = Integer.MIN_VALUE;
    private int zoneAreaMinY = Integer.MIN_VALUE;

    private boolean saveMeta(IsoMetaGrid grid, Path p) throws Exception {
        if (metaDisableRequested && meta.disabledReason() == null) {
            meta.disable("marking hooks failed repeatedly");
            Log.warn("map_meta.bin: marking hooks keep failing; the game saves this file for the rest of the session");
        }
        ensureGeometry(grid);
        area.markAll(meta.dirty(), null);
        GameMetaSource src = new GameMetaSource(grid);
        meta.setMaxFileSize(maxFileSize());
        MetaEngine.Result r = meta.save(src, p, grid);
        lastMeta = r;
        if (r.kind == MetaEngine.Kind.DISABLED) {
            setVanilla(true, r.fullReason);
            if (!reportedMetaDisabled) {
                reportedMetaDisabled = true;
                Log.warn("map_meta.bin: incremental saving disabled for this session: " + r.fullReason);
            }
            return false;
        }
        if (r.kind == MetaEngine.Kind.FULL) {
            afterMetaFull(grid, r);
        } else if (cfg.check && ++metaIncrementals % cfg.checkEvery == 0) {
            meta.check(src, r);
            if (!"ok".equals(r.check)) {
                Log.warn("map_meta.bin check: " + r.check);
                for (MetaFormat.CellDiff d : r.checkDiffs) {
                    Log.warn("  " + d + (meta.wasMarked(d.index()) ? " [was marked]" : " [NOT marked]"));
                }
                if (r.healFailed) {
                    // Our bytes are known to be wrong and were not rewritten: the game saves this file now.
                    meta.invalidate();
                    setVanilla(true, "check found a difference and the rewrite failed");
                    Log.warn("map_meta.bin: the game saves this file instead");
                    return false;
                }
                buildOwners(grid);
            }
        }
        metaFailures = 0;
        flushPending = true;
        return true;
    }

    private boolean reportedMetaDisabled;
    private boolean reportedZonesDisabled;

    private void afterMetaFull(IsoMetaGrid grid, MetaEngine.Result r) {
        long t0 = System.nanoTime();
        int[] counts = buildOwners(grid);
        Log.info("map_meta.bin full write (" + r.fullReason + "): " + Log.bytes(r.dataLength) + " in " + Log.ms(r.nanos)
                + "; " + counts[0] + " rooms, " + counts[1] + " buildings, " + counts[2]
                + " outside their cell's bounds (indexed in " + Log.ms(System.nanoTime() - t0) + "); hooks so far: " + hookSummary());
    }

    /** Indexes rooms/buildings whose bounds miss the cell that stores them, so marking finds that cell. */
    private int[] buildOwners(IsoMetaGrid grid) {
        int gx = grid.gridX();
        int gy = grid.gridY();
        IdentityIntMap m = new IdentityIntMap(64);
        int rooms = 0;
        int buildings = 0;
        for (int x = 0; x < gx; x++) {
            for (int y = 0; y < gy; y++) {
                IsoMetaCell cell = grid.getCell(x, y);
                if (cell == null || cell.info == null) {
                    continue;
                }
                int cx = (grid.minX + x) * 256;
                int cy = (grid.minY + y) * 256;
                int idx = x * gy + y;
                ArrayList<RoomDef> rl = cell.roomList;
                for (int i = 0, n = rl.size(); i < n; i++) {
                    RoomDef r = rl.get(i);
                    rooms++;
                    if (!overlaps(r.x, r.y, r.x2, r.y2, cx, cy)) {
                        m.put(r, idx);
                    }
                }
                ArrayList<BuildingDef> bl = cell.buildings;
                for (int i = 0, n = bl.size(); i < n; i++) {
                    BuildingDef b = bl.get(i);
                    buildings++;
                    if (!overlaps(b.x, b.y, b.x2, b.y2, cx, cy)) {
                        m.put(b, idx);
                    }
                }
            }
        }
        ownersGridY = gy;
        owners = m;
        return new int[]{rooms, buildings, m.size()};
    }

    /** Whether the tile rectangle [x1, x2) x [y1, y2) (x2/y2 exclusive, as RoomDef/BuildingDef keep them) touches the cell at (cx, cy). */
    static boolean overlaps(int x1, int y1, int x2, int y2, int cx, int cy) {
        int ex = Math.max(x1, x2 - 1);
        int ey = Math.max(y1, y2 - 1);
        return x1 <= cx + 255 && ex >= cx && y1 <= cy + 255 && ey >= cy;
    }

    private long[] zoneAreaSnap = new long[0];

    private boolean saveZones(IsoMetaGrid grid, Path p) throws Exception {
        if (zonesDisableRequested && zones.disabledReason() == null) {
            zones.disable("marking hooks failed repeatedly");
            Log.warn("map_zone.bin: marking hooks keep failing; the game saves this file for the rest of the session");
        }
        ensureGeometry(grid);
        DirtyCells za = zoneArea;
        area.markAll(null, za);
        if (zoneAreaSnap.length != za.words()) {
            zoneAreaSnap = new long[za.words()];
        }
        long[] snap = zoneAreaSnap;
        za.snapshotAndClear(snap);
        int fromArea = 0;
        if (zones.armed()) {
            int gy = za.gridY();
            for (int i = DirtyCells.nextSet(snap, 0); i >= 0 && i < za.size(); i = DirtyCells.nextSet(snap, i + 1)) {
                IsoMetaCell cell = grid.getCell(i / gy, i % gy);
                if (cell == null) {
                    continue;
                }
                for (int c = 0; c < 1024; c++) {
                    if (!cell.hasChunk(c)) {
                        continue;
                    }
                    IsoMetaChunk chunk = cell.getChunk(c);
                    for (int k = 0, n = chunk.getZonesSize(); k < n; k++) {
                        zones.mark(chunk.getZone(k));
                        fromArea++;
                    }
                }
            }
        }
        GameZoneSource src = new GameZoneSource(grid, IsoWorld.instance != null ? IsoWorld.instance.getSpawnedZombieZone() : null);
        zones.setMaxFileSize(maxFileSize());
        ZoneEngine.Result r = zones.save(src, p, grid);
        lastZones = r;
        if (r.kind == ZoneEngine.Kind.DISABLED) {
            setVanilla(false, r.fullReason);
            if (!reportedZonesDisabled) {
                reportedZonesDisabled = true;
                Log.warn("map_zone.bin: incremental saving disabled for this session: " + r.fullReason);
            }
            return false;
        }
        if (r.kind == ZoneEngine.Kind.FULL) {
            Log.info("map_zone.bin full write (" + r.fullReason + "): " + r.zonesWritten + " zones, "
                    + zones.table().size() + " strings, " + Log.bytes(r.dataLength) + " in " + Log.ms(r.nanos));
        } else if (cfg.check && ++zoneIncrementals % cfg.checkEvery == 0) {
            zones.check(src, r);
            if (!"ok".equals(r.check)) {
                Log.warn("map_zone.bin check: " + r.check + " (" + fromArea + " zone references from the loaded area this save)");
                for (ZoneFormat.ZoneDiff d : r.checkDiffs) {
                    Log.warn("  " + d);
                }
                if (r.healFailed) {
                    zones.invalidate();
                    setVanilla(false, "check found a difference and the rewrite failed");
                    Log.warn("map_zone.bin: the game saves this file instead");
                    return false;
                }
            }
        }
        zoneFailures = 0;
        flushPending = true;
        return true;
    }

    MetaEngine.Result lastMetaResult() {
        return lastMeta;
    }

    ZoneEngine.Result lastZonesResult() {
        return lastZones;
    }

    IdentityIntMap owners() {
        return owners;
    }

    // ------------------------------------------------------------------ other files

    /** OnEnter of ChunkSaveWorker.writeBufferToDisk (World Streamer thread): true = written here. */
    boolean writeBufferToDisk(String fileName, ByteBufferPooledObject buffer) {
        if (fileName == null || buffer == null || multiplayer()) {
            return false;
        }
        flushIfPending();
        Path p = Path.of(fileName).toAbsolutePath().normalize();
        if (p.endsWith("map_meta.bin") || p.endsWith("map_zone.bin")) {
            // The game is about to replace one of our files (we fell back this save): drop the mapping first.
            synchronized (lock) {
                if (meta.isMapped(p)) {
                    meta.invalidate();
                }
                if (zones.isMapped(p)) {
                    zones.invalidate();
                }
            }
        }
        if (!cfg.fastWrites) {
            return false;
        }
        if (Core.getInstance().isNoSave()) {
            return true;
        }
        long t0 = System.nanoTime();
        try {
            ByteBuffer data = buffer.slice();
            FastWriter.write(p, data, cfg.flush);
            synchronized (this) {
                fastWrites++;
                fastWriteBytes += data.limit();
                fastWriteNanos += System.nanoTime() - t0;
            }
            return true;
        } catch (Throwable t) {
            long n;
            synchronized (this) {
                n = ++fastWriteFailures;
            }
            if (n <= 10 || n % 100 == 0) {
                Log.warn("fast write of " + fileName + " failed (" + n + " so far); the game writes it instead", t);
            }
            return false;
        }
    }

    /**
     * Flushes our in-place writes to storage (msync / fsync). Runs on the World Streamer thread at
     * its first file write after a hot save, never on the main thread in the steady state, so our
     * last hot save is on disk about as soon as the game's own hot-save files are written.
     */
    void flushIfPending() {
        if (!flushPending || !cfg.flush) {
            return;
        }
        flushPending = false;
        long t0 = System.nanoTime();
        synchronized (lock) {
            for (SaveFile f : new SaveFile[]{meta.file(), zones.file()}) {
                if (f != null && f.isOpen()) {
                    try {
                        f.force();
                    } catch (Throwable t) {
                        Log.warn("flush of " + f.path() + " failed (the OS writes it back later anyway)", t);
                    }
                }
            }
        }
        synchronized (this) {
            flushes++;
            flushNanos += System.nanoTime() - t0;
        }
    }

    synchronized String flushStats() {
        return flushes + " flushes, " + Log.ms(flushNanos) + " on the streamer thread";
    }

    synchronized String fastWriteStats() {
        return fastWrites + " files, " + Log.bytes(fastWriteBytes) + ", " + Log.ms(fastWriteNanos) + " on the streamer thread"
                + (fastWriteFailures > 0 ? ", " + fastWriteFailures + " failed" : "");
    }

    // ------------------------------------------------------------------ lifecycle

    /** OnEnter of IsoMetaGrid.save(): the game truncates and rewrites both files itself. */
    void fullSaveEnter() {
        synchronized (lock) {
            boolean had = meta.file() != null || zones.file() != null;
            meta.invalidate();
            zones.invalidate();
            if (had) {
                Log.info("game full save (" + Thread.currentThread().getName() + "): our files closed, the game writes map_meta.bin and map_zone.bin; fast writes so far: "
                        + fastWriteStats() + "; " + flushStats());
            }
        }
    }

    /** OnEnter of IsoMetaGrid.Dispose(): the world is being unloaded. */
    void worldDisposed() {
        synchronized (lock) {
            meta.invalidate();
            zones.invalidate();
            owners = null;
            zoneArea = null;
            area.clear();
        }
    }

    /** OnEnter of IsoMetaGrid.loadZone(): zones are about to be replaced. */
    void zonesLoading() {
        synchronized (lock) {
            zones.invalidate();
        }
    }

    // ------------------------------------------------------------------ dirty marking

    void chunkMapUpdated(int minX, int minY, int maxX, int maxY, Object map) {
        area.update(map, minX, minY, maxX - 1, maxY - 1, meta.dirty(), zoneArea);
    }

    void room(RoomDef r) {
        fault();
        DirtyCells d = meta.dirty();
        if (d == null || r == null) {
            return;
        }
        d.markTileRect(r.x, r.y, Math.max(r.x, r.x2 - 1), Math.max(r.y, r.y2 - 1));
        owner(d, r);
        BuildingDef b = r.building;
        if (b != null) {
            // Room changes can show up through the building (setAllExplored, alarms); cheap to include.
            owner(d, b);
        }
    }

    void building(BuildingDef b) {
        fault();
        DirtyCells d = meta.dirty();
        if (d == null || b == null) {
            return;
        }
        d.markTileRect(b.x, b.y, Math.max(b.x, b.x2 - 1), Math.max(b.y, b.y2 - 1));
        owner(d, b);
    }

    private void owner(DirtyCells d, Object o) {
        IdentityIntMap m = owners;
        if (m != null) {
            int idx = m.get(o);
            if (idx >= 0) {
                int gy = ownersGridY;
                d.markIndex(idx / gy, idx % gy);
            }
        }
    }

    private static void fault() {
        Runnable f = markFault;
        if (f != null) {
            f.run();
        }
    }

    void isoRoom(IsoRoom r) {
        if (r != null) {
            room(r.def);
        }
    }

    void chunk(IsoChunk c) {
        fault();
        DirtyCells d = meta.dirty();
        if (d != null && c != null) {
            d.markTile(c.wx * 8, c.wy * 8);
        }
    }

    void square(IsoGridSquare sq) {
        if (sq == null) {
            return;
        }
        IsoRoom r = sq.getRoom();
        if (r != null) {
            room(r.def);
        } else {
            DirtyCells d = meta.dirty();
            if (d != null) {
                d.markTile(sq.getX(), sq.getY());
            }
        }
    }

    void zone(Object z) {
        fault();
        zones.mark(z);
    }

    void zoneChunk(IsoChunk c) {
        DirtyCells za = zoneArea;
        if (za != null && c != null) {
            za.markTile(c.wx * 8, c.wy * 8);
        }
    }

    void zoneRemoved() {
        zones.markStructureChanged("zone removed");
    }
}
