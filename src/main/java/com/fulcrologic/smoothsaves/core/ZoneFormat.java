package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * The map_zone.bin format of {@code IsoMetaGrid.saveZone(ByteBuffer)} (build 42.23):
 *
 * <pre>
 * 'Z' 'O' 'N' 'E'  int version
 * int nStrings; nStrings x String            (String = short byteLength + UTF-8, see StringCodec)
 * int nZones;   per zone (Zone.save(ByteBuffer, Map)):
 *   short nameIdx; short typeIdx;
 *   int x; int y; byte z; int w; int h; byte geometryType (0 INVALID=rectangle, 1 Point, 2 Polyline, 3 Polygon)
 *   if geometryType != 0: [if 2: byte polylineWidth]; short nPoints; nPoints x int
 *   int hourLastSeen; byte haveConstruction; int lastActionTimestamp
 *   short originalNameIdx; long uuidMsb; long uuidLsb
 * int nSpawned; per entry: String name; int n; n x (long msb, long lsb)
 * </pre>
 * The string table is a set of every zone's name, type and original name in arbitrary order; the
 * loader maps index to string, so two files are equivalent when they agree after resolving
 * indices ("normalized").
 */
public final class ZoneFormat {
    private ZoneFormat() {
    }

    public static final int MIN_VERSION = 215;
    public static final int GEOM_RECTANGLE = 0;
    public static final int GEOM_POLYLINE = 2;
    public static final int MAX_STRINGS = 32767;

    /** Where things are in a map_zone.bin image. {@code zoneOffset[n]} is where the spawned section starts. */
    public record Layout(int version, List<String> strings, int countOffset, int[] zoneOffset, int end) {
        public int zones() {
            return zoneOffset.length - 1;
        }

        public int spawnedStart() {
            return zoneOffset[zoneOffset.length - 1];
        }
    }

    /** One zone record with raw string indices (reused while walking a file). */
    public static final class Rec {
        public int nameIdx;
        public int typeIdx;
        public int origIdx;
        public int x;
        public int y;
        public byte z;
        public int w;
        public int h;
        public int geom;
        public int polylineWidth;
        public int[] points = new int[16];
        public int nPoints;
        public int hourLastSeen;
        public byte haveConstruction;
        public int lastActionTimestamp;
        public long msb;
        public long lsb;

        public int[] pointsCopy() {
            return Arrays.copyOf(points, nPoints);
        }
    }

    /**
     * Whether a record with this geometry byte carries points. Mirrors the loader: an ordinal
     * outside 0..3 is read as 0 (rectangle, no points).
     */
    public static boolean hasPoints(int geom) {
        return geom >= 1 && geom <= 3;
    }

    public static void writeHeader(ByteBuffer out, int version) {
        out.put((byte) 'Z').put((byte) 'O').put((byte) 'N').put((byte) 'E');
        out.putInt(version);
    }

    public static int readVersion(ByteBuffer data) {
        if (data.limit() < 8 || data.get(0) != 'Z' || data.get(1) != 'O' || data.get(2) != 'N' || data.get(3) != 'E') {
            throw new IllegalArgumentException("not a map_zone.bin (bad magic)");
        }
        return data.getInt(4);
    }

    /** Reads the record at {@code pos} into {@code r} (absolute reads) and returns the position after it. */
    public static int readRecord(ByteBuffer d, int pos, Rec r) {
        int p = pos;
        r.nameIdx = d.getShort(p);
        r.typeIdx = d.getShort(p + 2);
        r.x = d.getInt(p + 4);
        r.y = d.getInt(p + 8);
        r.z = d.get(p + 12);
        r.w = d.getInt(p + 13);
        r.h = d.getInt(p + 17);
        r.geom = d.get(p + 21);
        p += 22;
        r.polylineWidth = 0;
        r.nPoints = 0;
        if (hasPoints(r.geom)) {
            if (r.geom == GEOM_POLYLINE) {
                r.polylineWidth = d.get(p) & 0xFF;
                p++;
            }
            int n = d.getShort(p);
            p += 2;
            if (n < 0) {
                throw new IllegalArgumentException("negative point count at " + (p - 2));
            }
            if (r.points.length < n) {
                r.points = new int[Math.max(n, r.points.length * 2)];
            }
            for (int i = 0; i < n; i++) {
                r.points[i] = d.getInt(p);
                p += 4;
            }
            r.nPoints = n;
        }
        r.hourLastSeen = d.getInt(p);
        r.haveConstruction = d.get(p + 4);
        r.lastActionTimestamp = d.getInt(p + 5);
        r.origIdx = d.getShort(p + 9);
        r.msb = d.getLong(p + 11);
        r.lsb = d.getLong(p + 19);
        return p + 27;
    }

    /** Writes a record from raw fields (the inverse of {@link #readRecord}). */
    public static void writeRecord(ByteBuffer out, Rec r) {
        out.putShort((short) r.nameIdx);
        out.putShort((short) r.typeIdx);
        out.putInt(r.x);
        out.putInt(r.y);
        out.put(r.z);
        out.putInt(r.w);
        out.putInt(r.h);
        out.put((byte) r.geom);
        if (hasPoints(r.geom)) {
            if (r.geom == GEOM_POLYLINE) {
                out.put((byte) r.polylineWidth);
            }
            out.putShort((short) r.nPoints);
            for (int i = 0; i < r.nPoints; i++) {
                out.putInt(r.points[i]);
            }
        }
        out.putInt(r.hourLastSeen);
        out.put(r.haveConstruction);
        out.putInt(r.lastActionTimestamp);
        out.putShort((short) r.origIdx);
        out.putLong(r.msb);
        out.putLong(r.lsb);
    }

    /** Reads the string table at {@code pos}; returns the strings and leaves the end in {@code end[0]}. */
    static List<String> readStrings(ByteBuffer d, int pos, int[] end) {
        int n = d.getInt(pos);
        if (n < 0 || n > 1_000_000) {
            throw new IllegalArgumentException("implausible string count " + n);
        }
        ByteBuffer in = d.duplicate().position(pos + 4);
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(StringCodec.read(in));
        }
        end[0] = in.position();
        return out;
    }

    /** Walks {@code data[0, limit)} and returns its layout (does not keep the records). */
    public static Layout parseLayout(ByteBuffer data) {
        int version = readVersion(data);
        if (version < MIN_VERSION) {
            throw new IllegalArgumentException("map_zone.bin version " + version + " < " + MIN_VERSION + " not supported");
        }
        int[] end = new int[1];
        List<String> strings = readStrings(data, 8, end);
        int countOffset = end[0];
        int n = data.getInt(countOffset);
        if (n < 0) {
            throw new IllegalArgumentException("negative zone count");
        }
        int[] off = new int[n + 1];
        Rec r = new Rec();
        int p = countOffset + 4;
        for (int i = 0; i < n; i++) {
            off[i] = p;
            p = readRecord(data, p, r);
        }
        off[n] = p;
        int spawnedEnd = skipSpawned(data, p);
        return new Layout(version, strings, countOffset, off, spawnedEnd);
    }

    static int skipSpawned(ByteBuffer d, int pos) {
        int n = d.getInt(pos);
        ByteBuffer in = d.duplicate().position(pos + 4);
        for (int i = 0; i < n; i++) {
            StringCodec.skip(in);
            int k = in.getInt();
            in.position(in.position() + k * 16);
        }
        return in.position();
    }

    /** One spawned-zombie-zone entry. */
    public record Spawned(String name, long[] uuids) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Spawned s && name.equals(s.name) && Arrays.equals(uuids, s.uuids);
        }

        @Override
        public int hashCode() {
            return name.hashCode() * 31 + Arrays.hashCode(uuids);
        }
    }

    public static List<Spawned> readSpawned(ByteBuffer d, int pos) {
        int n = d.getInt(pos);
        ByteBuffer in = d.duplicate().position(pos + 4);
        List<Spawned> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String name = StringCodec.read(in);
            int k = in.getInt();
            long[] u = new long[k * 2];
            for (int j = 0; j < k * 2; j++) {
                u[j] = in.getLong();
            }
            out.add(new Spawned(name, u));
        }
        return out;
    }

    public static void writeSpawned(ByteBuffer out, List<Spawned> entries) {
        out.putInt(entries.size());
        for (Spawned s : entries) {
            StringCodec.write(out, s.name());
            out.putInt(s.uuids().length / 2);
            for (long v : s.uuids()) {
                out.putLong(v);
            }
        }
    }

    /** One differing zone (by list position) between two files after resolving strings. */
    public record ZoneDiff(int index, String name, String type, int x, int y, String fields) {
        @Override
        public String toString() {
            return "zone #" + index + " '" + name + "' type '" + type + "' at " + x + "," + y + ": " + fields;
        }
    }

    /** Normalized comparison result. */
    public record Comparison(boolean equal, String problem, int zonesA, int zonesB, List<ZoneDiff> diffs,
                             int totalDiffs, boolean spawnedDiffers) {
        public String summary() {
            if (equal) {
                return "identical";
            }
            if (problem != null) {
                return problem;
            }
            StringBuilder sb = new StringBuilder();
            if (zonesA != zonesB) {
                sb.append("zone count ").append(zonesA).append(" vs ").append(zonesB).append("; ");
            }
            sb.append(totalDiffs).append(" zones differ");
            if (spawnedDiffers) {
                sb.append("; spawned-zombie section differs");
            }
            return sb.toString();
        }
    }

    private static String str(List<String> t, int idx) {
        return idx >= 0 && idx < t.size() ? t.get(idx) : null;
    }

    /**
     * Compares two map_zone.bin images as the loader would see them: string indices resolved, all
     * other fields exact, zones in list order, spawned section in order. Reports up to
     * {@code maxReport} differing zones (all are counted).
     */
    public static Comparison compareNormalized(ByteBuffer a, int lenA, ByteBuffer b, int lenB, int maxReport) {
        ByteBuffer va = a.duplicate().position(0).limit(lenA).slice();
        ByteBuffer vb = b.duplicate().position(0).limit(lenB).slice();
        Layout la;
        Layout lb;
        try {
            la = parseLayout(va);
            lb = parseLayout(vb);
        } catch (RuntimeException e) {
            return new Comparison(false, "unparseable: " + e, 0, 0, List.of(), 0, false);
        }
        if (la.version() != lb.version()) {
            return new Comparison(false, "version " + la.version() + " vs " + lb.version(), la.zones(), lb.zones(),
                    List.of(), 0, false);
        }
        List<ZoneDiff> diffs = new ArrayList<>();
        int total = 0;
        Rec ra = new Rec();
        Rec rb = new Rec();
        int n = Math.min(la.zones(), lb.zones());
        List<String> ta = la.strings();
        List<String> tb = lb.strings();
        StringBuilder f = new StringBuilder();
        for (int i = 0; i < n; i++) {
            readRecord(va, la.zoneOffset()[i], ra);
            readRecord(vb, lb.zoneOffset()[i], rb);
            f.setLength(0);
            if (!Objects.equals(str(ta, ra.nameIdx), str(tb, rb.nameIdx))) {
                f.append("name ").append(str(ta, ra.nameIdx)).append("->").append(str(tb, rb.nameIdx)).append(' ');
            }
            if (!Objects.equals(str(ta, ra.typeIdx), str(tb, rb.typeIdx))) {
                f.append("type ").append(str(ta, ra.typeIdx)).append("->").append(str(tb, rb.typeIdx)).append(' ');
            }
            if (!Objects.equals(str(ta, ra.origIdx), str(tb, rb.origIdx))) {
                f.append("originalName ").append(str(ta, ra.origIdx)).append("->").append(str(tb, rb.origIdx)).append(' ');
            }
            if (ra.x != rb.x || ra.y != rb.y || ra.z != rb.z || ra.w != rb.w || ra.h != rb.h) {
                f.append("bounds ");
            }
            if (ra.geom != rb.geom || ra.polylineWidth != rb.polylineWidth || ra.nPoints != rb.nPoints
                    || !Arrays.equals(ra.points, 0, ra.nPoints, rb.points, 0, rb.nPoints)) {
                f.append("geometry ");
            }
            if (ra.hourLastSeen != rb.hourLastSeen) {
                f.append("hourLastSeen ").append(ra.hourLastSeen).append("->").append(rb.hourLastSeen).append(' ');
            }
            if (ra.haveConstruction != rb.haveConstruction) {
                f.append("haveConstruction ").append(ra.haveConstruction).append("->").append(rb.haveConstruction).append(' ');
            }
            if (ra.lastActionTimestamp != rb.lastActionTimestamp) {
                f.append("lastActionTimestamp ").append(ra.lastActionTimestamp).append("->").append(rb.lastActionTimestamp).append(' ');
            }
            if (ra.msb != rb.msb || ra.lsb != rb.lsb) {
                f.append("uuid ");
            }
            if (!f.isEmpty()) {
                total++;
                if (diffs.size() < maxReport) {
                    diffs.add(new ZoneDiff(i, str(tb, rb.nameIdx), str(tb, rb.typeIdx), rb.x, rb.y, f.toString().trim()));
                }
            }
        }
        total += Math.abs(la.zones() - lb.zones());
        boolean spawned = !readSpawned(va, la.spawnedStart()).equals(readSpawned(vb, lb.spawnedStart()));
        boolean equal = total == 0 && !spawned;
        return new Comparison(equal, null, la.zones(), lb.zones(), diffs, total, spawned);
    }
}
