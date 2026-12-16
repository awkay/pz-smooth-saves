package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * A parsed map_zone.bin with strings resolved. It is a {@link ZoneSource}: each {@link Zone}
 * object stands in for a game {@code Zone} (its identity is the dirty-mark key), and
 * {@link #writeVanilla} mimics the game's serializer, including its HashSet-ordered string table.
 */
public final class ZoneModel implements ZoneSource {
    /** A zone with resolved strings; mutable so tests can change it like the game does. */
    public static final class Zone {
        public String name;
        public String type;
        public String originalName;
        public int x;
        public int y;
        public byte z;
        public int w;
        public int h;
        public int geom;
        public int polylineWidth;
        public int[] points = new int[0];
        public int hourLastSeen;
        public byte haveConstruction;
        public int lastActionTimestamp;
        public long msb;
        public long lsb;

        public Zone copy() {
            Zone c = new Zone();
            c.name = name;
            c.type = type;
            c.originalName = originalName;
            c.x = x;
            c.y = y;
            c.z = z;
            c.w = w;
            c.h = h;
            c.geom = geom;
            c.polylineWidth = polylineWidth;
            c.points = points.clone();
            c.hourLastSeen = hourLastSeen;
            c.haveConstruction = haveConstruction;
            c.lastActionTimestamp = lastActionTimestamp;
            c.msb = msb;
            c.lsb = lsb;
            return c;
        }

        /** Writes this zone's record against {@code table} (what Zone.save(ByteBuffer, Map) does). */
        public void write(ByteBuffer out, StringTable table) {
            ZoneFormat.Rec r = new ZoneFormat.Rec();
            r.nameIdx = index(table, name);
            r.typeIdx = index(table, type);
            r.origIdx = index(table, originalName);
            r.x = x;
            r.y = y;
            r.z = z;
            r.w = w;
            r.h = h;
            r.geom = geom;
            r.polylineWidth = polylineWidth;
            r.points = points;
            r.nPoints = points.length;
            r.hourLastSeen = hourLastSeen;
            r.haveConstruction = haveConstruction;
            r.lastActionTimestamp = lastActionTimestamp;
            r.msb = msb;
            r.lsb = lsb;
            ZoneFormat.writeRecord(out, r);
        }

        private static int index(StringTable t, String s) {
            int i = t.indexOf(s);
            if (i < 0) {
                // Same failure as the game: Map.get returns null and shortValue() throws.
                throw new NullPointerException("string not in table: " + s);
            }
            return i;
        }
    }

    public int version;
    /** The file's own table order (as parsed). */
    public List<String> fileStrings;
    public final ArrayList<Zone> zones;
    public List<ZoneFormat.Spawned> spawned;

    public ZoneModel(int version, List<String> fileStrings, ArrayList<Zone> zones, List<ZoneFormat.Spawned> spawned) {
        this.version = version;
        this.fileStrings = fileStrings;
        this.zones = zones;
        this.spawned = spawned;
    }

    public static ZoneModel parse(ByteBuffer data) {
        ZoneFormat.Layout l = ZoneFormat.parseLayout(data);
        ArrayList<Zone> zones = new ArrayList<>(l.zones());
        ZoneFormat.Rec r = new ZoneFormat.Rec();
        List<String> t = l.strings();
        for (int i = 0; i < l.zones(); i++) {
            ZoneFormat.readRecord(data, l.zoneOffset()[i], r);
            Zone z = new Zone();
            z.name = t.get(r.nameIdx);
            z.type = t.get(r.typeIdx);
            z.originalName = t.get(r.origIdx);
            z.x = r.x;
            z.y = r.y;
            z.z = r.z;
            z.w = r.w;
            z.h = r.h;
            z.geom = r.geom;
            z.polylineWidth = r.polylineWidth;
            z.points = r.pointsCopy();
            z.hourLastSeen = r.hourLastSeen;
            z.haveConstruction = r.haveConstruction;
            z.lastActionTimestamp = r.lastActionTimestamp;
            z.msb = r.msb;
            z.lsb = r.lsb;
            zones.add(z);
        }
        return new ZoneModel(l.version(), new ArrayList<>(t), zones, ZoneFormat.readSpawned(data, l.spawnedStart()));
    }

    /** Writes the whole file with {@code table}'s order. */
    public void write(ByteBuffer out, StringTable table) {
        ZoneFormat.writeHeader(out, version);
        table.write(out);
        out.putInt(zones.size());
        for (Zone z : zones) {
            z.write(out, table);
        }
        ZoneFormat.writeSpawned(out, spawned);
    }

    @Override
    public int zoneCount() {
        return zones.size();
    }

    @Override
    public Object zoneRef(int i) {
        return zones.get(i);
    }

    @Override
    public String name(int i) {
        return zones.get(i).name;
    }

    @Override
    public String type(int i) {
        return zones.get(i).type;
    }

    @Override
    public String originalName(int i) {
        return zones.get(i).originalName;
    }

    @Override
    public void writeRecord(int i, ByteBuffer out, StringTable table) {
        zones.get(i).write(out, table);
    }

    @Override
    public void writeSpawned(ByteBuffer out) {
        ZoneFormat.writeSpawned(out, spawned);
    }

    /** Like the game: the table is {@code new ArrayList<>(HashSet of name, originalName, type)}. */
    @Override
    public void writeVanilla(ByteBuffer out) {
        HashSet<String> set = new HashSet<>();
        for (Zone z : zones) {
            set.add(z.name);
            set.add(z.originalName);
            set.add(z.type);
        }
        write(out, StringTable.of(new ArrayList<>(set)));
    }

    @Override
    public Object listIdentity() {
        return zones;
    }

    /** Distinct strings by first use. */
    public HashMap<String, Integer> usage() {
        HashMap<String, Integer> m = new HashMap<>();
        for (Zone z : zones) {
            m.merge(z.name, 1, Integer::sum);
            m.merge(z.type, 1, Integer::sum);
            m.merge(z.originalName, 1, Integer::sum);
        }
        return m;
    }
}
