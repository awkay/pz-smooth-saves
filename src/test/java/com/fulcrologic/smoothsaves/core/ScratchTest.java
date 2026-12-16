package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

/** Released scratch buffers come back at their previous size: one allocation, no overflow re-runs. */
class ScratchTest {
    @Test
    void releaseFreesTheBuffersButRemembersTheirSize() {
        Scratch s = new Scratch();
        int[] runs = {0};
        s.reference().fill(b -> {
            runs[0]++;
            b.put(new byte[24 << 20]);
        });
        assertTrue(runs[0] > 1, "grew from 1 MiB by overflowing: " + runs[0] + " runs");
        int grown = s.reference().capacity();
        s.release();
        assertEquals(0, s.bytes(), "nothing held after release");
        runs[0] = 0;
        ByteBuffer b = s.reference().fill(buf -> {
            runs[0]++;
            buf.put(new byte[24 << 20]);
        });
        assertEquals(1, runs[0], "one serialization pass after release");
        assertEquals(grown, s.reference().capacity());
        assertEquals(24 << 20, b.position());
    }
}
