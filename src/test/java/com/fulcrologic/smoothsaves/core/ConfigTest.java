package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {
    @TempDir
    Path dir;

    @Test
    void missingFileIsCreatedWithTheDefaults() throws Exception {
        Path f = dir.resolve("Zomboid").resolve("smoothsaves.properties");
        Config c = Config.loadOrCreate(f);
        assertTrue(Files.exists(f));
        assertTrue(c.meta && c.zones && c.fastWrites);
        assertFalse(c.check);
        assertEquals(1, c.checkEvery);
        assertEquals(1 << 20, c.padBytes);
        assertEquals(1, c.logEvery);
        assertEquals("auto", c.mapping);
        assertTrue(c.flush);
        Config again = Config.loadOrCreate(f);
        assertEquals(c.toString(), again.toString());
        assertTrue(again.problems().isEmpty(), again.problems().toString());
    }

    @Test
    void valuesInlineCommentsAndBadInputs() {
        Config c = Config.fromText("""
                meta=off          # incremental map_meta.bin
                zones=false
                fastWrites=on
                check=no
                checkEvery=10
                padBytes=0
                logEvery=0
                bogus=1
                """);
        assertFalse(c.meta);
        assertFalse(c.zones);
        assertTrue(c.fastWrites);
        assertFalse(c.check);
        assertEquals(10, c.checkEvery);
        assertEquals(0, c.padBytes);
        assertEquals(0, c.logEvery);
        assertEquals(1, c.problems().size());
        Config m = Config.fromText("mapping=OFF\nflush=off\n");
        assertEquals("off", m.mapping);
        assertFalse(m.flush);
        assertEquals("auto", Config.fromText("mapping=sometimes\n").mapping);
        Config bad = Config.fromText("checkEvery=0\npadBytes=-5\nmeta=maybe\nlogEvery=x\n");
        assertEquals(1, bad.checkEvery);
        assertEquals(1 << 20, bad.padBytes);
        assertTrue(bad.meta);
        assertEquals(1, bad.logEvery);
        assertEquals(4, bad.problems().size(), bad.problems().toString());
    }
}
