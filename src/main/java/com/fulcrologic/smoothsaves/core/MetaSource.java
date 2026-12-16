package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;

/**
 * What {@link MetaEngine} needs from the world: the grid geometry, one cell record at a time, the
 * variable part 1, and the game's own full serialization as the reference for self-checks.
 * The game adapter reads {@code IsoMetaGrid}; tests use {@link MetaModel}.
 */
public interface MetaSource {
    int minX();

    int minY();

    int maxX();

    int maxY();

    /** Number of grid columns as the game writes them ({@code IsoMetaGrid.gridX()}). */
    int gridX();

    /** Number of grid rows ({@code IsoMetaGrid.gridY()}). */
    int gridY();

    /** Writes the record of grid index (x, y): room count, rooms, building count, buildings. */
    void writeCell(int x, int y, ByteBuffer out);

    /** Writes part 1 (the game's {@code savePart(out, 1, false)}). */
    void writePart1(ByteBuffer out);

    /** Writes the complete file the way the game does ({@code IsoMetaGrid.save(ByteBuffer)}). */
    void writeVanilla(ByteBuffer out);
}
