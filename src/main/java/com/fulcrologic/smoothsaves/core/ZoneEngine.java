package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Incremental writer of map_zone.bin through a {@link SaveFile} (memory-mapped or positional).
 *
 * <p>Full write: our serialization with a stable string table, verified against the game's by
 * normalized comparison, recording each zone record's offset and an identity map zone -> index.
 * Incremental: (1) structure checks (same list, no removals or reorders, the zone count field and
 * known positions intact), (2) re-serialize each dirty zone through the game's own record writer
 * and copy it in place if its length is unchanged, (3) append new zones, (4) rewrite the
 * spawned-zombie section. Anything else forces a full write.
 */
public final class ZoneEngine {
    public enum Kind { INCREMENTAL, FULL, DISABLED }

    public static final class Result {
        public Kind kind;
        public String fullReason;
        public int zonesWritten;
        public int zonesAppended;
        public int marked;
        public long bytesWritten;
        public long nanos;
        public String check;
        public long checkNanos;
        public List<ZoneFormat.ZoneDiff> checkDiffs = List.of();
        public int dataLength;
        /** Full writes: how many serializations it took for ours and the game's to agree (1 normally). */
        public int selfCheckAttempts;
        /** Check mode found a difference and the healing full write did not happen: the file is known to be wrong. */
        public boolean healFailed;

        @Override
        public String toString() {
            return kind + (fullReason != null ? "(" + fullReason + ")" : "") + " zones=" + zonesWritten
                    + " appended=" + zonesAppended + " bytes=" + bytesWritten + (check != null ? " check=" + check : "");
        }
    }

    /** Positions whose zone reference is re-checked every save to catch removals/reorders. */
    static final int SAMPLES = 64;

    private final long padBytes;
    private long maxFileSize;
    private final Scratch scratch;
    private final GrowableBuffer rec = new GrowableBuffer(4096);
    private final GrowableBuffer spawned = new GrowableBuffer(4096);

    private final DirtySet dirty = new DirtySet(1 << 20);
    private volatile boolean armed;
    private volatile String structureChanged;

    private SaveFile file;
    private final SaveFile.Factory files;
    private volatile String pendingFull;
    private List<String> seeds = StringTable.DEFAULT_SEEDS;
    private Path path;
    private Object identity;
    private Object listIdentity;
    private StringTable table;
    private int version;
    private int countOffset;
    private int[] zoneOffset = new int[0];
    private int known;
    private IdentityIntMap indexOf;
    private IdentityHashMap<Object, int[]> duplicates;
    private final int[] samplePos = new int[SAMPLES];
    private final Object[] sampleRef = new Object[SAMPLES];
    private String disabledReason;
    private long[] lastDirty = new long[0];
    private final int[] dirtyIdx = new int[1];

    public ZoneEngine(long padBytes, long maxFileSize, Scratch scratch) {
        this(padBytes, maxFileSize, scratch, SaveFile.MAPPED);
    }

    public ZoneEngine(long padBytes, long maxFileSize, Scratch scratch, SaveFile.Factory files) {
        this.padBytes = padBytes;
        this.maxFileSize = maxFileSize;
        this.scratch = scratch;
        this.files = files;
    }

    /** Strings added to the table at full writes even if no zone uses them yet (see {@link StringTable#DEFAULT_SEEDS}). */
    public void setSeedStrings(List<String> seeds) {
        this.seeds = List.copyOf(seeds);
    }

    /** Makes the next save a full write (any thread), e.g. after a marking hook failed. */
    public void requestFull(String reason) {
        pendingFull = reason;
    }

    /** Marks a zone dirty (any thread). Ignored until the first full write. */
    public void mark(Object zone) {
        if (armed) {
            dirty.mark(zone);
        }
    }

    public boolean armed() {
        return armed;
    }

    /** Signals that the zones list changed in a way the size check cannot see (a removal). */
    public void markStructureChanged(String why) {
        if (armed) {
            structureChanged = why;
        }
    }

    public String disabledReason() {
        return disabledReason;
    }

    public SaveFile file() {
        return file;
    }

    public StringTable table() {
        return table;
    }

    public int knownZones() {
        return known;
    }

    /** Largest file the game can read back whole (padding is capped below it); 0 = no cap. Applies to the next full write or remap. */
    public void setMaxFileSize(long max) {
        this.maxFileSize = max;
    }

    public boolean isMapped(Path p) {
        return file != null && file.isOpen() && file.path().equals(p);
    }

    public IdentityIntMap indexMap() {
        return indexOf;
    }

    public void invalidate() {
        armed = false;
        if (file != null) {
            file.close();
        }
        file = null;
        identity = null;
        listIdentity = null;
        path = null;
        indexOf = null;
        duplicates = null;
        known = 0;
        structureChanged = null;
        dirty.clear();
    }

    public void disable(String reason) {
        invalidate();
        disabledReason = reason;
    }

    /** Whether zone index {@code i} was written by the last incremental save because it was marked. */
    public boolean wasMarked(int i) {
        return DirtyCells.isSet(lastDirty, i);
    }

    public Result save(ZoneSource src, Path target, Object id) throws IOException {
        Result r = new Result();
        long t0 = System.nanoTime();
        try {
            if (disabledReason != null) {
                r.kind = Kind.DISABLED;
                r.fullReason = disabledReason;
                return r;
            }
            String why = structureReason(src, target, id);
            if (why == null) {
                why = file.guard();
            }
            if (why != null) {
                full(src, target, id, why, r);
            } else {
                incremental(src, r);
            }
            finishFile();
            return r;
        } finally {
            r.nanos = System.nanoTime() - t0;
            r.dataLength = file != null && file.isOpen() ? (int) file.dataLength() : 0;
        }
    }

    private void finishFile() throws IOException {
        if (file != null && file.isOpen()) {
            file.finish();
        }
    }

    private String structureReason(ZoneSource src, Path target, Object id) {
        if (file == null || table == null || indexOf == null) {
            return "first save";
        }
        String forced = pendingFull;
        if (forced != null) {
            return forced;
        }
        if (id != identity) {
            return "different world";
        }
        if (!target.equals(path)) {
            return "save path changed";
        }
        if (src.listIdentity() != listIdentity) {
            return "zones list replaced";
        }
        String sc = structureChanged;
        if (sc != null) {
            return sc;
        }
        int n = src.zoneCount();
        if (n < known) {
            return "zones removed (" + known + " -> " + n + ")";
        }
        if (known > 0 && src.zoneRef(known - 1) != sampleRef[SAMPLES - 1]) {
            return "zones reordered or removed (last known zone moved)";
        }
        for (int k = 0; k < SAMPLES; k++) {
            if (sampleRef[k] != null && src.zoneRef(samplePos[k]) != sampleRef[k]) {
                return "zones reordered or removed (zone #" + samplePos[k] + " changed)";
            }
        }
        return null;
    }

    private void recordSamples(ZoneSource src) {
        Arrays.fill(sampleRef, null);
        if (known == 0) {
            return;
        }
        for (int k = 0; k < SAMPLES; k++) {
            int pos = (int) ((long) k * (known - 1) / (SAMPLES - 1));
            samplePos[k] = pos;
            sampleRef[k] = src.zoneRef(pos);
        }
    }

    private String missingString(ZoneSource src, int i) {
        if (!table.contains(src.name(i))) {
            return src.name(i);
        }
        if (!table.contains(src.type(i))) {
            return src.type(i);
        }
        if (!table.contains(src.originalName(i))) {
            return src.originalName(i);
        }
        return null;
    }

    private void incremental(ZoneSource src, Result r) throws IOException {
        int n = src.zoneCount();
        // 1. Which known zones are dirty.
        if (lastDirty.length < ((known + 63) >>> 6)) {
            lastDirty = new long[(known + 63 + 1024) >>> 6];
        } else {
            Arrays.fill(lastDirty, 0);
        }
        final long[] bits = lastDirty;
        final int[] count = dirtyIdx;
        count[0] = 0;
        boolean overflow = dirty.drain(o -> {
            int i = indexOf.get(o);
            if (i >= 0 && i < known) {
                if ((bits[i >>> 6] & (1L << (i & 63))) == 0) {
                    bits[i >>> 6] |= 1L << (i & 63);
                    count[0]++;
                }
                if (duplicates != null) {
                    int[] more = duplicates.get(o);
                    if (more != null) {
                        for (int j : more) {
                            bits[j >>> 6] |= 1L << (j & 63);
                        }
                    }
                }
            }
        });
        if (overflow) {
            full(src, path, identity, "too many dirty zones", r);
            return;
        }
        r.marked = count[0];
        // 2. Rewrite dirty zones in place.
        for (int i = DirtyCells.nextSet(bits, 0); i >= 0 && i < known; i = DirtyCells.nextSet(bits, i + 1)) {
            String missing = missingString(src, i);
            if (missing != null) {
                full(src, path, identity, "new string '" + missing + "' (zone #" + i + ")", r);
                return;
            }
            final int zi = i;
            ByteBuffer b = rec.fill(buf -> src.writeRecord(zi, buf, table));
            int len = b.position();
            int expected = zoneOffset[i + 1] - zoneOffset[i];
            if (len != expected) {
                full(src, path, identity, "zone #" + i + " record length " + expected + " -> " + len, r);
                return;
            }
            file.write(zoneOffset[i], b, len);
            r.zonesWritten++;
            r.bytesWritten += len;
        }
        // 3 and 4. New zones go after the last record, followed by the regenerated spawned-zombie
        // section. Both are assembled in one buffer and copied with a single write (after any
        // remap), and the zone count is updated last, so the window in which a process crash
        // would leave the old count in front of new bytes is one copy plus one int store.
        int oldEnd = zoneOffset[known];
        ByteBuffer tail = spawned.buffer();
        int[] appendedLen = n > known ? new int[n - known] : null;
        if (n > known) {
            for (int i = known; i < n; i++) {
                Object ref = src.zoneRef(i);
                if (indexOf.get(ref) >= 0) {
                    full(src, path, identity, "zone #" + i + " appears twice or moved", r);
                    return;
                }
                String missing = missingString(src, i);
                if (missing != null) {
                    full(src, path, identity, "new string '" + missing + "' (appended zone #" + i + ")", r);
                    return;
                }
            }
        }
        final int first = known;
        tail = spawned.fill(buf -> {
            for (int i = first; i < n; i++) {
                int at = buf.position();
                src.writeRecord(i, buf, table);
                appendedLen[i - first] = buf.position() - at;
            }
            src.writeSpawned(buf);
        });
        int tlen = tail.position();
        long end = (long) oldEnd + tlen;
        if (maxFileSize > 0 && end > maxFileSize) {
            full(src, path, identity, "data would exceed the game's read buffer", r);
            return;
        }
        file.ensureCapacity(end);
        file.write(oldEnd, tail, tlen);
        if (n > known) {
            if (zoneOffset.length < n + 1) {
                zoneOffset = Arrays.copyOf(zoneOffset, Math.max(n + 1, zoneOffset.length + zoneOffset.length / 4));
            }
            int pos = oldEnd;
            for (int i = known; i < n; i++) {
                zoneOffset[i] = pos;
                pos += appendedLen[i - known];
                zoneOffset[i + 1] = pos;
                indexOf.put(src.zoneRef(i), i);
                r.bytesWritten += appendedLen[i - known];
            }
            r.zonesAppended = n - known;
            file.writeInt(countOffset, n);
            known = n;
            recordSamples(src);
        }
        file.setDataLength(end);
        r.bytesWritten += tlen;
        r.kind = Kind.INCREMENTAL;
    }

    private void full(ZoneSource src, Path target, Object id, String reason, Result r) throws IOException {
        StringTable previous = table;
        invalidate();
        pendingFull = null;
        // Arm before reading the world so changes made while we serialize are marked.
        armed = true;

        int n = 0;
        int[] offsets = null;
        int[] countOff = new int[1];
        ByteBuffer o = null;
        int len = 0;
        int ver = 0;
        StringTable t = null;
        // Two attempts, as in MetaEngine: only a repeatable difference disables the engine.
        for (int attempt = 1; ; attempt++) {
            ByteBuffer ref = scratch.reference().fill(src::writeVanilla);
            int refLen = ref.position();
            int v = ZoneFormat.readVersion(ref);
            StringTable table;
            try {
                table = StringTable.build(previous, src, seeds);
            } catch (IllegalStateException e) {
                disable(e.getMessage());
                r.kind = Kind.DISABLED;
                r.fullReason = disabledReason;
                return;
            }
            int count = src.zoneCount();
            int[] offs = new int[count + 1];
            GrowableBuffer ours = scratch.ours();
            // Ours differs from the game's only by the table (ours keeps more strings): size for both.
            ours.ensureCapacity(refLen + table.encodedSize() + 64);
            o = ours.fill(buf -> {
                ZoneFormat.writeHeader(buf, v);
                table.write(buf);
                countOff[0] = buf.position();
                buf.putInt(count);
                for (int i = 0; i < count; i++) {
                    offs[i] = buf.position();
                    src.writeRecord(i, buf, table);
                }
                offs[count] = buf.position();
                src.writeSpawned(buf);
            });
            len = o.position();
            ZoneFormat.Comparison cmp = ZoneFormat.compareNormalized(o, len, ref, refLen, 5);
            if (cmp.equal()) {
                n = count;
                offsets = offs;
                ver = v;
                t = table;
                r.selfCheckAttempts = attempt;
                break;
            }
            if (attempt == 2) {
                String first = cmp.diffs().isEmpty() ? "" : "; first: " + cmp.diffs().getFirst();
                disable("self-check failed twice: our serialization differs from the game's: " + cmp.summary() + first);
                r.kind = Kind.DISABLED;
                r.fullReason = disabledReason;
                return;
            }
        }
        if (maxFileSize > 0 && len > maxFileSize) {
            disable("map_zone.bin needs " + len + " bytes but the game reads back at most " + maxFileSize
                    + " (SliceY.SliceBuffer); the game cannot load it either way");
            r.kind = Kind.DISABLED;
            r.fullReason = disabledReason;
            return;
        }
        IdentityIntMap map = new IdentityIntMap(n + n / 8 + 16);
        IdentityHashMap<Object, int[]> dups = null;
        for (int i = 0; i < n; i++) {
            Object zr = src.zoneRef(i);
            int prev = map.put(zr, i);
            if (prev >= 0) {
                // The same zone object twice in the list: remember every index (first stays in the map).
                map.put(zr, prev);
                if (dups == null) {
                    dups = new IdentityHashMap<>();
                }
                int[] more = dups.get(zr);
                more = more == null ? new int[]{i} : appendInt(more, i);
                dups.put(zr, more);
            }
        }
        file = files.create(target, o, len, padBytes, maxFileSize);
        table = t;
        version = ver;
        countOffset = countOff[0];
        zoneOffset = offsets;
        known = n;
        indexOf = map;
        duplicates = dups;
        path = target;
        identity = id;
        listIdentity = src.listIdentity();
        recordSamples(src);
        r.kind = Kind.FULL;
        r.fullReason = reason;
        r.zonesWritten = n;
        r.bytesWritten = len;
    }

    private static int[] appendInt(int[] a, int v) {
        int[] b = Arrays.copyOf(a, a.length + 1);
        b[a.length] = v;
        return b;
    }

    /** Check mode: compare the mapped file with the game's serialization; on a difference, rewrite in full. */
    public void check(ZoneSource src, Result r) throws IOException {
        long t0 = System.nanoTime();
        try {
            if (file == null || !file.isOpen()) {
                r.check = "skipped";
                return;
            }
            ByteBuffer ref = scratch.reference().fill(src::writeVanilla);
            int refLen = ref.position();
            ByteBuffer mapped = file.dataView();
            ZoneFormat.Comparison cmp = ZoneFormat.compareNormalized(mapped, mapped.limit(), ref, refLen, 20);
            if (cmp.equal()) {
                r.check = "ok";
                return;
            }
            List<ZoneFormat.ZoneDiff> withMarks = new ArrayList<>();
            for (ZoneFormat.ZoneDiff d : cmp.diffs()) {
                withMarks.add(new ZoneFormat.ZoneDiff(d.index(), d.name(), d.type(), d.x(), d.y(),
                        d.fields() + (wasMarked(d.index()) ? " [was marked]" : " [NOT marked]")));
            }
            r.checkDiffs = withMarks;
            r.check = "DIFF(" + cmp.summary() + ")";
            Result healed = new Result();
            try {
                full(src, path, identity, "check mismatch", healed);
                finishFile();
            } catch (IOException | RuntimeException e) {
                invalidate();
                healed.kind = null;
                healed.fullReason = e.toString();
            }
            if (healed.kind == Kind.FULL) {
                r.check += " healed by full write";
            } else {
                r.healFailed = true;
                r.check += " heal failed: " + healed.fullReason;
            }
        } finally {
            r.checkNanos = System.nanoTime() - t0;
        }
    }

    public int version() {
        return version;
    }
}
