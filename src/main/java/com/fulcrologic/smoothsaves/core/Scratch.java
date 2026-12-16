package com.fulcrologic.smoothsaves.core;

/**
 * The two large serialization buffers shared by the meta and zone engines (they run one after the
 * other on the save thread). Holding them avoids re-allocating tens of MB per full write or check;
 * {@link #release()} drops them when neither is expected soon (check mode off) but remembers their
 * sizes, so the next full write allocates the right size once instead of growing 1, 2, 4 ... MB and
 * re-running the serialization after each overflow.
 */
public final class Scratch {
    private static final int MIN = 1 << 20;
    private GrowableBuffer ours;
    private GrowableBuffer reference;
    private int oursHint = MIN;
    private int referenceHint = MIN;

    /** Buffer for our own full serialization. */
    public GrowableBuffer ours() {
        if (ours == null) {
            ours = new GrowableBuffer(oursHint);
        }
        return ours;
    }

    /** Buffer for the game's reference serialization (self-check and check mode). */
    public GrowableBuffer reference() {
        if (reference == null) {
            reference = new GrowableBuffer(referenceHint);
        }
        return reference;
    }

    /** Bytes currently held. */
    public long bytes() {
        return (ours == null ? 0L : ours.capacity()) + (reference == null ? 0L : reference.capacity());
    }

    public void release() {
        if (ours != null) {
            oursHint = Math.max(oursHint, ours.capacity());
        }
        if (reference != null) {
            referenceHint = Math.max(referenceHint, reference.capacity());
        }
        ours = null;
        reference = null;
    }

    /** Size the next allocation of the reference buffer starts at. */
    public int referenceHint() {
        return reference != null ? reference.capacity() : referenceHint;
    }
}
