package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * A parsed map_meta.bin held in flat arrays (about 30 bytes per room/building), with part 1 kept
 * as opaque bytes. It is a {@link MetaSource}, so the engine can save it like a live world; tests
 * mutate it and compare incremental saves against full re-serialization.
 */
public final class MetaModel implements MetaSource {
    public final int version;
    public final int minX;
    public final int minY;
    public final int maxX;
    public final int maxY;
    /** Per cell index: first room / building in the flat arrays; length cells+1. */
    public final int[] roomStart;
    public final int[] buildingStart;
    public final long[] roomId;
    public final short[] roomFlags;
    public final long[] buildingId;
    public final byte[] alarmed;
    public final int[] keyId;
    public final byte[] seen;
    public final byte[] visited;
    public final int[] lootRespawnHour;
    public final int[] alarmDecay;
    public byte[] part1;

    private MetaModel(int version, int minX, int minY, int maxX, int maxY, int[] roomStart, int[] buildingStart,
                      long[] roomId, short[] roomFlags, long[] buildingId, byte[] alarmed, int[] keyId, byte[] seen,
                      byte[] visited, int[] lootRespawnHour, int[] alarmDecay, byte[] part1) {
        this.version = version;
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
        this.roomStart = roomStart;
        this.buildingStart = buildingStart;
        this.roomId = roomId;
        this.roomFlags = roomFlags;
        this.buildingId = buildingId;
        this.alarmed = alarmed;
        this.keyId = keyId;
        this.seen = seen;
        this.visited = visited;
        this.lootRespawnHour = lootRespawnHour;
        this.alarmDecay = alarmDecay;
        this.part1 = part1;
    }

    /** Parses {@code data[0, limit)} (absolute reads). */
    public static MetaModel parse(ByteBuffer data) {
        MetaFormat.Layout layout = MetaFormat.parseLayout(data);
        int n = layout.cells();
        int[] rs = new int[n + 1];
        int[] bs = new int[n + 1];
        int rooms = 0;
        int buildings = 0;
        for (int i = 0; i < n; i++) {
            int p = layout.cellOffset()[i];
            int r = data.getInt(p);
            int b = data.getInt(p + 4 + r * MetaFormat.ROOM_BYTES);
            rs[i] = rooms;
            bs[i] = buildings;
            rooms += r;
            buildings += b;
        }
        rs[n] = rooms;
        bs[n] = buildings;
        long[] rid = new long[rooms];
        short[] rf = new short[rooms];
        long[] bid = new long[buildings];
        byte[] al = new byte[buildings];
        int[] key = new int[buildings];
        byte[] se = new byte[buildings];
        byte[] vi = new byte[buildings];
        int[] loot = new int[buildings];
        int[] decay = new int[buildings];
        for (int i = 0; i < n; i++) {
            int p = layout.cellOffset()[i] + 4;
            for (int r = rs[i]; r < rs[i + 1]; r++) {
                rid[r] = data.getLong(p);
                rf[r] = data.getShort(p + 8);
                p += MetaFormat.ROOM_BYTES;
            }
            p += 4;
            for (int b = bs[i]; b < bs[i + 1]; b++) {
                bid[b] = data.getLong(p);
                al[b] = data.get(p + 8);
                key[b] = data.getInt(p + 9);
                se[b] = data.get(p + 13);
                vi[b] = data.get(p + 14);
                loot[b] = data.getInt(p + 15);
                decay[b] = data.getInt(p + 19);
                p += MetaFormat.BUILDING_BYTES;
            }
        }
        int end = layout.part0End();
        byte[] p1 = new byte[data.limit() - end];
        data.get(end, p1);
        return new MetaModel(layout.version(), layout.minX(), layout.minY(), layout.maxX(), layout.maxY(), rs, bs,
                rid, rf, bid, al, key, se, vi, loot, decay, p1);
    }

    public int cells() {
        return roomStart.length - 1;
    }

    public int index(int x, int y) {
        return x * gridY() + y;
    }

    @Override
    public int minX() {
        return minX;
    }

    @Override
    public int minY() {
        return minY;
    }

    @Override
    public int maxX() {
        return maxX;
    }

    @Override
    public int maxY() {
        return maxY;
    }

    @Override
    public int gridX() {
        return maxX - minX + 1;
    }

    @Override
    public int gridY() {
        return maxY - minY + 1;
    }

    @Override
    public void writeCell(int x, int y, ByteBuffer out) {
        int i = index(x, y);
        out.putInt(roomStart[i + 1] - roomStart[i]);
        for (int r = roomStart[i]; r < roomStart[i + 1]; r++) {
            out.putLong(roomId[r]);
            out.putShort(roomFlags[r]);
        }
        out.putInt(buildingStart[i + 1] - buildingStart[i]);
        for (int b = buildingStart[i]; b < buildingStart[i + 1]; b++) {
            out.putLong(buildingId[b]);
            out.put(alarmed[b]);
            out.putInt(keyId[b]);
            out.put(seen[b]);
            out.put(visited[b]);
            out.putInt(lootRespawnHour[b]);
            out.putInt(alarmDecay[b]);
        }
    }

    @Override
    public void writePart1(ByteBuffer out) {
        out.put(part1);
    }

    /** The reference serialization: header, all cells, part 1 (what the game's save would produce). */
    @Override
    public void writeVanilla(ByteBuffer out) {
        MetaFormat.writeFull(this, version, out, new int[cells() + 1]);
    }

    /** Grid index of the cell holding room {@code r}. */
    public int cellOfRoom(int r) {
        return cellOf(roomStart, r);
    }

    /** Grid index of the cell holding building {@code b}. */
    public int cellOfBuilding(int b) {
        return cellOf(buildingStart, b);
    }

    private static int cellOf(int[] start, int k) {
        int i = Arrays.binarySearch(start, k);
        if (i < 0) {
            return -i - 2;
        }
        // Several empty cells may share this start; the owner is the last one with start == k.
        while (i + 1 < start.length && start[i + 1] == k) {
            i++;
        }
        return i;
    }
}
