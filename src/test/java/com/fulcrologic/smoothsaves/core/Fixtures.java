package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/** Access to the real RealUSA save files in .fixtures/ (tests are skipped with a message if absent). */
public final class Fixtures {
    private Fixtures() {
    }

    public static Path dir() {
        return Path.of(System.getProperty("smoothsaves.fixtures", ".fixtures"));
    }

    public static Path require(String name) {
        Path p = dir().resolve(name);
        assumeTrue(Files.isRegularFile(p), "fixture " + p + " is absent; skipping (copy a RealUSA save's " + name + " there)");
        return p;
    }

    private static ByteBuffer meta;
    private static ByteBuffer zone;

    /** map_meta.bin contents (read-only view, position 0, limit = file length). */
    public static synchronized ByteBuffer meta() {
        if (meta == null) {
            meta = read(require("map_meta.bin"));
        }
        return meta.duplicate();
    }

    public static synchronized ByteBuffer zone() {
        if (zone == null) {
            zone = read(require("map_zone.bin"));
        }
        return zone.duplicate();
    }

    private static ByteBuffer read(Path p) {
        try {
            return ByteBuffer.wrap(Files.readAllBytes(p)).asReadOnlyBuffer();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static byte[] bytes(ByteBuffer b) {
        byte[] out = new byte[b.limit()];
        b.get(0, out);
        return out;
    }

    /** A writable heap copy. */
    public static ByteBuffer copy(ByteBuffer b) {
        ByteBuffer c = ByteBuffer.allocate(b.limit());
        c.put(0, b, 0, b.limit());
        return c;
    }
}
