package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

/** Spec test 1: map_meta.bin round trip on the real fixture. */
class MetaFormatTest {

    @Test
    void fixtureRoundTripIsByteIdentical() {
        ByteBuffer data = Fixtures.meta();
        long t0 = System.nanoTime();
        MetaModel model = MetaModel.parse(data);
        long parse = System.nanoTime() - t0;
        MetaFormat.Layout parsed = MetaFormat.parseLayout(data);

        ByteBuffer out = ByteBuffer.allocate(data.limit() + 1024);
        int[] offsets = new int[model.cells() + 1];
        t0 = System.nanoTime();
        int len = MetaFormat.writeFull(model, model.version, out, offsets);
        long write = System.nanoTime() - t0;

        assertEquals(data.limit(), len, "length");
        assertEquals(data, out.flip(), "bytes");
        assertTrue(java.util.Arrays.equals(parsed.cellOffset(), offsets), "writer offsets equal parser offsets");

        int roomTotal = model.roomStart[model.cells()];
        int buildingTotal = model.buildingStart[model.cells()];
        int withData = 0;
        for (int i = 0; i < model.cells(); i++) {
            if (parsed.cellLength(i) > 8) {
                withData++;
            }
        }
        System.out.printf("[fixture meta] version=%d grid=%dx%d cells=%d withData=%d rooms=%d buildings=%d part0End=%d part1=%dB parse=%s write=%s%n",
                model.version, model.gridX(), model.gridY(), model.cells(), withData, roomTotal, buildingTotal,
                parsed.part0End(), model.part1.length, Log.ms(parse), Log.ms(write));
        assertEquals(461 * 294, model.cells());
        // Each cell's offset is the previous one plus 8 + 10*rooms + 23*buildings.
        for (int i = 0; i < model.cells(); i++) {
            int rooms = model.roomStart[i + 1] - model.roomStart[i];
            int blds = model.buildingStart[i + 1] - model.buildingStart[i];
            assertEquals(8 + 10 * rooms + 23 * blds, parsed.cellLength(i), "cell " + i);
        }
    }

    @Test
    void compareFindsTheChangedCellAndTail() {
        ByteBuffer data = Fixtures.meta();
        MetaModel model = MetaModel.parse(data);
        MetaFormat.Layout layout = MetaFormat.parseLayout(data);
        ByteBuffer b = Fixtures.copy(data);
        // Flip a building's alarmed byte in some cell with buildings.
        int bld = model.buildingStart[model.cells()] / 2;
        int cell = model.cellOfBuilding(bld);
        int off = layout.cellOffset()[cell] + 4 + (model.roomStart[cell + 1] - model.roomStart[cell]) * 10 + 4
                + (bld - model.buildingStart[cell]) * 23 + 8;
        b.put(off, (byte) (b.get(off) ^ 1));
        b.put(layout.part0End(), (byte) (b.get(layout.part0End()) ^ 1));
        MetaFormat.Comparison c = MetaFormat.compare(data, data.limit(), b, b.limit());
        assertFalse(c.identical());
        assertEquals(1, c.cells().size());
        assertEquals(cell, c.cells().getFirst().index());
        assertEquals(1, c.cells().getFirst().bytesDiffering());
        assertTrue(c.tailDiffers());
        assertTrue(MetaFormat.compare(data, data.limit(), data, data.limit()).identical());
    }
}
