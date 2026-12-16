package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;

/**
 * What {@link ZoneEngine} needs from the world: the zones in list order (with an identity per
 * zone), their strings, one record at a time encoded against our string table, the spawned-zombie
 * section, and the game's own full serialization as the reference.
 */
public interface ZoneSource {
    int zoneCount();

    /** The object identifying zone {@code i} (the {@code Zone} instance); dirty marks refer to it. */
    Object zoneRef(int i);

    String name(int i);

    String type(int i);

    String originalName(int i);

    /** Writes zone {@code i}'s record using {@code table}'s indices ({@code Zone.save(out, table.map())}). */
    void writeRecord(int i, ByteBuffer out, StringTable table);

    /** Writes the spawned-zombie-zone section ({@code int n} and entries). */
    void writeSpawned(ByteBuffer out);

    /** Writes the complete file the way the game does ({@code IsoMetaGrid.saveZone(ByteBuffer)}). */
    void writeVanilla(ByteBuffer out);

    /** The zones list object; a different one forces a full write. */
    Object listIdentity();
}
