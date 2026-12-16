package com.fulcrologic.smoothsaves.core;

import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * A reusable big-endian heap buffer for serializers that cannot report their size up front
 * (vanilla's {@code save(ByteBuffer)} methods). {@link #fill} runs the writer and, on overflow,
 * doubles the buffer and runs it again.
 */
public final class GrowableBuffer {
    /** Hard cap so a runaway writer cannot exhaust the game heap (the real files are tens of MB). */
    public static final int MAX = 512 << 20;
    private ByteBuffer buf;

    public GrowableBuffer(int initialCapacity) {
        buf = ByteBuffer.allocate(Math.max(64, initialCapacity));
    }

    /** Clears the buffer, runs {@code writer}, retrying with a larger buffer on overflow. Returns the buffer (position = length). */
    public ByteBuffer fill(Consumer<ByteBuffer> writer) {
        while (true) {
            buf.clear();
            try {
                writer.accept(buf);
                return buf;
            } catch (BufferOverflowException e) {
                grow(buf.capacity() * 2L);
            }
        }
    }

    /** Ensures room for at least {@code capacity} bytes (contents discarded). */
    public void ensureCapacity(int capacity) {
        if (buf.capacity() < capacity) {
            grow(Math.max(capacity, buf.capacity() * 2L));
        }
    }

    private void grow(long newCapacity) {
        if (buf.capacity() >= MAX) {
            throw new IllegalStateException("serialization does not fit in " + MAX + " bytes");
        }
        buf = ByteBuffer.allocate((int) Math.min(MAX, newCapacity));
    }

    public ByteBuffer buffer() {
        return buf;
    }

    public int capacity() {
        return buf.capacity();
    }
}
