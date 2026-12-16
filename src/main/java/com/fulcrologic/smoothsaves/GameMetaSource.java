package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.MetaSource;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import zombie.iso.BuildingDef;
import zombie.iso.IsoMetaCell;
import zombie.iso.IsoMetaGrid;
import zombie.iso.RoomDef;

/**
 * {@link MetaSource} over the live {@code IsoMetaGrid}. {@link #writeCell} is the per-cell body of
 * the game's {@code IsoMetaGrid.savePart(output, 0, false)} (build 42.23); the full-write
 * self-check proves it still matches the game byte for byte.
 */
final class GameMetaSource implements MetaSource {
    final IsoMetaGrid grid;

    GameMetaSource(IsoMetaGrid grid) {
        this.grid = grid;
    }

    @Override
    public int minX() {
        return grid.minX;
    }

    @Override
    public int minY() {
        return grid.minY;
    }

    @Override
    public int maxX() {
        return grid.maxX;
    }

    @Override
    public int maxY() {
        return grid.maxY;
    }

    @Override
    public int gridX() {
        return grid.gridX();
    }

    @Override
    public int gridY() {
        return grid.gridY();
    }

    @Override
    public void writeCell(int x, int y, ByteBuffer out) {
        IsoMetaCell cell = grid.getCell(x, y);
        if (cell == null || cell.info == null) {
            out.putInt(0);
            out.putInt(0);
            return;
        }
        // Counts are written after the records they count, so the record is self-consistent even
        // if another thread changes a list meanwhile (the length check or check mode then notices).
        int countPos = out.position();
        out.putInt(0);
        int rooms = 0;
        ArrayList<RoomDef> roomList = cell.roomList;
        for (int i = 0, n = roomList.size(); i < n; i++) {
            RoomDef r = roomList.get(i);
            if (r.userDefined) {
                continue;
            }
            out.putLong(r.metaId);
            short flags = 0;
            if (r.explored) {
                flags |= 1;
            }
            if (r.lightsActive) {
                flags |= 2;
            }
            if (r.doneSpawn) {
                flags |= 4;
            }
            if (r.isRoofFixed()) {
                flags |= 8;
            }
            out.putShort(flags);
            rooms++;
        }
        out.putInt(countPos, rooms);
        countPos = out.position();
        out.putInt(0);
        int buildings = 0;
        ArrayList<BuildingDef> list = cell.buildings;
        for (int i = 0, n = list.size(); i < n; i++) {
            BuildingDef b = list.get(i);
            if (b.isUserDefined()) {
                continue;
            }
            out.putLong(b.metaId);
            out.put((byte) (b.alarmed ? 1 : 0));
            out.putInt(b.getKeyId());
            out.put((byte) (b.seen ? 1 : 0));
            out.put((byte) (b.isHasBeenVisited() ? 1 : 0));
            out.putInt(b.lootRespawnHour);
            out.putInt(b.alarmDecay);
            buildings++;
        }
        out.putInt(countPos, buildings);
    }

    @Override
    public void writePart1(ByteBuffer out) {
        grid.savePart(out, 1, false);
    }

    @Override
    public void writeVanilla(ByteBuffer out) {
        grid.save(out);
    }
}
