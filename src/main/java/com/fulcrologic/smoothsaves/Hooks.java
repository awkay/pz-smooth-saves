package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.Log;
import zombie.iso.BuildingDef;
import zombie.iso.IsoChunk;
import zombie.iso.IsoChunkMap;
import zombie.iso.IsoMetaGrid;
import zombie.iso.RoomDef;
import zombie.iso.areas.IsoBuilding;
import zombie.iso.areas.IsoRoom;
import zombie.iso.objects.IsoLightSwitch;
import zombie.util.ByteBufferPooledObject;

/**
 * Entry points for the advice that ZombieBuddy inlines into game methods. Every method catches
 * everything: an exception must never escape into the game. Save hooks answer "false" (let the
 * game do it) on any error.
 */
public final class Hooks {
    private Hooks() {
    }

    // Counters (diagnostic, racy increments): which hooks fire, reported at full writes.
    public static final int ROOM_SET_EXPLORED = 0;
    public static final int ROOM_SET_ROOF_FIXED = 1;
    public static final int BUILDING_SET_ALARMED = 2;
    public static final int BUILDING_SET_VISITED = 3;
    public static final int BUILDING_SET_KEY_ID = 4;
    public static final int BUILDING_SET_ALL_EXPLORED = 5;
    public static final int ALARM = 6;
    public static final int ZOMBIES = 7;
    public static final int RANDOMIZE = 8;
    public static final int LOOT_RESPAWN = 9;
    public static final int ISO_BUILDING_EXPLORED = 10;
    public static final int LIGHT_SWITCH = 11;
    public static final int REGION_REMOVE = 12;
    public static final int ZONE_HOUR_SEEN = 13;
    public static final int ZONE_LAST_ACTION = 14;
    public static final int ZONE_CONSTRUCTION = 15;
    public static final int ZONE_NAMES = 16;
    public static final int ZONE_GEOMETRY = 17;
    public static final int ZONE_DISPOSE = 18;
    public static final int ZONE_STORY = 19;
    public static final int ZONE_CHUNK = 20;
    public static final int AREA = 21;
    public static final int ZONE_REMOVED = 22;
    public static final int FULL_SAVE = 23;
    public static final int FAST_WRITE = 24;
    public static final int HOT_SAVE = 25;

    static final String[] NAMES = {
            "room.setExplored", "room.setRoofFixed", "building.setAlarmed", "building.setHasBeenVisited",
            "building.setKeyId", "building.setAllExplored", "doAlarm", "zombieSpawn", "buildingStory",
            "lootRespawn", "isoBuilding.setAllExplored", "lightSwitch", "regionRemove", "zone.setHourSeen",
            "zone.setLastAction", "zone.setHaveConstruction", "zone.names", "zone.geometry", "zone.Dispose",
            "zoneStory", "vehicleStory", "chunkMap.update", "removeZone", "fullSave", "writeBufferToDisk",
            "hotSave"
    };

    /** After this many failures of the hooks concerning one file, that file is saved by the game for the session. */
    static final int ERROR_CAP = 1000;
    private static final int[] errors = new int[4];
    private static volatile boolean brokenMeta;
    private static volatile boolean brokenZones;

    /** Which file(s) a hook marks for: SmoothSaves.META, SmoothSaves.ZONES, or both. */
    static int filesOf(int id) {
        return switch (id) {
            case ZONE_HOUR_SEEN, ZONE_LAST_ACTION, ZONE_CONSTRUCTION, ZONE_NAMES, ZONE_GEOMETRY, ZONE_DISPOSE,
                 ZONE_STORY, ZONE_CHUNK, ZONE_REMOVED -> SmoothSaves.ZONES;
            case AREA, FULL_SAVE -> SmoothSaves.META | SmoothSaves.ZONES;
            default -> SmoothSaves.META;
        };
    }

    private static boolean broken(int which) {
        return ((which & SmoothSaves.META) == 0 || brokenMeta) && ((which & SmoothSaves.ZONES) == 0 || brokenZones);
    }

    /**
     * A hook concerning {@code which} file(s) failed. The change it was recording may be lost, so
     * the next save of those files is a full write. After {@link #ERROR_CAP} failures for a file,
     * incremental saving of that file stops for the session and the game saves it.
     */
    private static void error(String where, Throwable t, int which) {
        int n;
        synchronized (errors) {
            n = ++errors[which];
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.markingFailed(which, where);
            if (n <= 5) {
                Log.warn("hook " + where + " failed; the next save of the affected file is a full write", t);
            }
            if (n == ERROR_CAP && which != 0) {
                if ((which & SmoothSaves.META) != 0) {
                    brokenMeta = true;
                }
                if ((which & SmoothSaves.ZONES) != 0) {
                    brokenZones = true;
                }
                s.markingBroken(which);
                Log.warn("hook " + where + " failed " + ERROR_CAP + " times; the game saves the affected file(s) itself "
                        + "for the rest of the session (no incremental saving, no marking)");
            }
        } catch (Throwable ignored) {
            // nothing more we can do; never throw into the game
        }
    }

    /** Tests: forget past hook errors. */
    static void resetErrors() {
        synchronized (errors) {
            java.util.Arrays.fill(errors, 0);
        }
        brokenMeta = false;
        brokenZones = false;
    }

    // ------------------------------------------------------------------ save path

    public static boolean saveToSaveBufferMap(IsoMetaGrid grid, String fileName) {
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(HOT_SAVE);
            return s.saveToSaveBufferMap(grid, fileName);
        } catch (Throwable t) {
            error("saveToSaveBufferMap", t, 0);
            return false;
        }
    }

    public static void saveToBufferMapEnter() {
        try {
            SmoothSaves.get().saveToBufferMapEnter();
        } catch (Throwable t) {
            error("saveToBufferMap enter", t, 0);
        }
    }

    public static void saveToBufferMapExit() {
        try {
            SmoothSaves.get().saveToBufferMapExit();
        } catch (Throwable t) {
            error("saveToBufferMap exit", t, 0);
        }
    }

    public static boolean writeBufferToDisk(String fileName, ByteBufferPooledObject buffer) {
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(FAST_WRITE);
            return s.writeBufferToDisk(fileName, buffer);
        } catch (Throwable t) {
            error("writeBufferToDisk", t, 0);
            return false;
        }
    }

    public static void fullSaveEnter() {
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(FULL_SAVE);
            s.fullSaveEnter();
        } catch (Throwable t) {
            error("IsoMetaGrid.save", t, SmoothSaves.META | SmoothSaves.ZONES);
        }
    }

    public static void worldDisposed() {
        try {
            SmoothSaves.get().worldDisposed();
        } catch (Throwable t) {
            error("IsoMetaGrid.Dispose", t, SmoothSaves.META | SmoothSaves.ZONES);
        }
    }

    public static void zonesLoading() {
        try {
            SmoothSaves.get().zonesLoading();
        } catch (Throwable t) {
            error("IsoMetaGrid.loadZone", t, SmoothSaves.ZONES);
        }
    }

    public static void zoneRemoved() {
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(ZONE_REMOVED);
            s.zoneRemoved();
        } catch (Throwable t) {
            error("IsoMetaGrid.removeZone", t, SmoothSaves.ZONES);
        }
    }

    // ------------------------------------------------------------------ marking

    public static void chunkMapUpdated(IsoChunkMap map) {
        if (broken(filesOf(AREA)) || map == null) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(AREA);
            s.chunkMapUpdated(map.getWorldXMinTiles(), map.getWorldYMinTiles(), map.getWorldXMaxTiles(),
                    map.getWorldYMaxTiles(), map);
        } catch (Throwable t) {
            error("IsoChunkMap.update", t, filesOf(AREA));
        }
    }

    public static void room(RoomDef room, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            s.room(room);
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void isoRoom(IsoRoom room, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            s.isoRoom(room);
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void building(BuildingDef def, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            s.building(def);
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void isoBuilding(IsoBuilding building, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            if (building != null) {
                s.building(building.getDef());
            }
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void chunk(IsoChunk chunk, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            s.chunk(chunk);
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void lightSwitch(IsoLightSwitch sw) {
        if (broken(SmoothSaves.META)) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(LIGHT_SWITCH);
            if (sw != null) {
                s.square(sw.getSquare());
            }
        } catch (Throwable t) {
            error(NAMES[LIGHT_SWITCH], t, SmoothSaves.META);
        }
    }

    public static void zone(Object zone, int id) {
        if (broken(filesOf(id))) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(id);
            s.zone(zone);
        } catch (Throwable t) {
            error(NAMES[id], t, filesOf(id));
        }
    }

    public static void zoneChunk(IsoChunk chunk) {
        if (broken(SmoothSaves.ZONES)) {
            return;
        }
        try {
            SmoothSaves s = SmoothSaves.get();
            s.countHook(ZONE_CHUNK);
            s.zoneChunk(chunk);
        } catch (Throwable t) {
            error(NAMES[ZONE_CHUNK], t, SmoothSaves.ZONES);
        }
    }
}
