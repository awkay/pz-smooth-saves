package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Spec test 4: map_zone.bin round trip on the real fixture. */
class ZoneFormatTest {

    @Test
    void fixtureRoundTripWithFileOrderIsByteIdentical() {
        ByteBuffer data = Fixtures.zone();
        long t0 = System.nanoTime();
        ZoneModel m = ZoneModel.parse(data);
        long parse = System.nanoTime() - t0;
        ZoneFormat.Layout l = ZoneFormat.parseLayout(data);
        ByteBuffer out = ByteBuffer.allocate(data.limit() + 1024);
        t0 = System.nanoTime();
        m.write(out, StringTable.of(m.fileStrings));
        long write = System.nanoTime() - t0;
        int len = out.position();
        assertEquals(l.end(), data.limit(), "file ends right after the spawned section");
        assertEquals(data.limit(), len);
        assertEquals(data, out.flip());

        int polys = 0;
        int lines = 0;
        int points = 0;
        int empty = 0;
        for (ZoneModel.Zone z : m.zones) {
            if (z.geom == 3) polys++;
            if (z.geom == 2) lines++;
            if (z.geom == 1) points++;
            if (z.name.isEmpty()) empty++;
        }
        System.out.printf("[fixture zones] version=%d strings=%d zones=%d polygons=%d polylines=%d points=%d emptyNames=%d spawned=%d parse=%s write=%s%n",
                m.version, m.fileStrings.size(), m.zones.size(), polys, lines, points, empty, m.spawned.size(),
                Log.ms(parse), Log.ms(write));
        System.out.println("[fixture zones] strings: " + m.fileStrings);
    }

    @Test
    void fixtureWithStableOrderIsNormalizedEqual() {
        ByteBuffer data = Fixtures.zone();
        ZoneModel m = ZoneModel.parse(data);
        StringTable stable = StringTable.build(null, m);
        ByteBuffer out = ByteBuffer.allocate(data.limit() + 1024);
        m.write(out, stable);
        int len = out.position();
        assertEquals(data.limit(), len, "same strings, same length");
        ZoneFormat.Comparison c = ZoneFormat.compareNormalized(out, len, data, data.limit(), 10);
        assertTrue(c.equal(), c.summary());
        // A rebuilt table starting from this one keeps the order exactly.
        assertEquals(stable.strings(), StringTable.build(stable, m).strings());
        // A shuffled order is still normalized-equal.
        List<String> shuffled = new ArrayList<>(m.fileStrings);
        Collections.shuffle(shuffled, new Random(42));
        ByteBuffer out2 = ByteBuffer.allocate(data.limit() + 1024);
        m.write(out2, StringTable.of(shuffled));
        assertTrue(ZoneFormat.compareNormalized(out2, out2.position(), data, data.limit(), 10).equal());
    }

    @Test
    void normalizedCompareReportsFieldLevelDifferences() {
        ByteBuffer data = Fixtures.zone();
        ZoneModel m = ZoneModel.parse(data);
        m.zones.get(10).hourLastSeen += 5;
        m.zones.get(20).haveConstruction ^= 1;
        m.zones.get(30).name = m.zones.get(31).type;
        ByteBuffer out = ByteBuffer.allocate(data.limit() + 1024);
        m.write(out, StringTable.of(m.fileStrings));
        ZoneFormat.Comparison c = ZoneFormat.compareNormalized(out, out.position(), data, data.limit(), 10);
        assertFalse(c.equal());
        assertEquals(3, c.totalDiffs(), c.summary());
        assertEquals(10, c.diffs().get(0).index());
        assertTrue(c.diffs().get(0).fields().startsWith("hourLastSeen"), c.diffs().get(0).fields());
        assertTrue(c.diffs().get(1).fields().startsWith("haveConstruction"));
        assertTrue(c.diffs().get(2).fields().startsWith("name"));
    }
}
