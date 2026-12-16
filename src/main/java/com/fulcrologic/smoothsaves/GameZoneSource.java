package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.StringCodec;
import com.fulcrologic.smoothsaves.core.StringTable;
import com.fulcrologic.smoothsaves.core.ZoneSource;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import zombie.iso.IsoMetaGrid;
import zombie.iso.zones.Zone;

/**
 * {@link ZoneSource} over {@code IsoMetaGrid.zones}. Records are written by the game's own
 * {@code Zone.save(ByteBuffer, Map)} against our string table, so the record format is always the
 * game's; only the file framing (header, table, count, spawned section) is ours, and the full-write
 * self-check compares it with {@code IsoMetaGrid.saveZone}.
 */
final class GameZoneSource implements ZoneSource {
    final IsoMetaGrid grid;
    final ArrayList<Zone> zones;
    private final Map<String, ArrayList<UUID>> spawned;

    GameZoneSource(IsoMetaGrid grid, Map<String, ArrayList<UUID>> spawned) {
        this.grid = grid;
        this.zones = grid.zones;
        this.spawned = spawned;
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
        return zones.get(i).getName();
    }

    @Override
    public String type(int i) {
        return zones.get(i).getType();
    }

    @Override
    public String originalName(int i) {
        return zones.get(i).getOriginalName();
    }

    @Override
    public void writeRecord(int i, ByteBuffer out, StringTable table) {
        zones.get(i).save(out, table.map());
    }

    /** As the end of {@code IsoMetaGrid.saveZone}: iterate the same HashMap the game iterates. */
    @Override
    public void writeSpawned(ByteBuffer out) {
        if (spawned == null) {
            out.putInt(0);
            return;
        }
        out.putInt(spawned.size());
        for (Map.Entry<String, ArrayList<UUID>> e : spawned.entrySet()) {
            StringCodec.write(out, e.getKey());
            ArrayList<UUID> ids = e.getValue();
            out.putInt(ids.size());
            for (int k = 0; k < ids.size(); k++) {
                UUID u = ids.get(k);
                out.putLong(u.getMostSignificantBits());
                out.putLong(u.getLeastSignificantBits());
            }
        }
    }

    @Override
    public void writeVanilla(ByteBuffer out) {
        grid.saveZone(out);
    }

    @Override
    public Object listIdentity() {
        return zones;
    }
}
