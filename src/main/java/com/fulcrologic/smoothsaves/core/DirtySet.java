package com.fulcrologic.smoothsaves.core;

import java.util.function.Consumer;

/**
 * Thread-safe identity set of objects marked dirty (zones). Marking an object that is already in
 * the set allocates nothing; the table only grows when the set holds more distinct objects than
 * ever before, and is kept between snapshots, so steady-state marking is allocation-free.
 * The snapshot hands the objects to the caller and clears the set under one lock.
 */
public final class DirtySet {
    private Object[] table = new Object[256];
    private int size;
    private boolean overflowed;
    private final int maxSize;

    /**
     * @param maxSize beyond this many distinct objects the set stops recording and reports
     *                {@link #overflowed()}, which callers treat as "everything may be dirty".
     */
    public DirtySet(int maxSize) {
        this.maxSize = maxSize;
    }

    public synchronized void mark(Object o) {
        if (o == null || overflowed) {
            return;
        }
        Object[] t = table;
        int mask = t.length - 1;
        int i = mix(System.identityHashCode(o)) & mask;
        while (true) {
            Object cur = t[i];
            if (cur == null) {
                break;
            }
            if (cur == o) {
                return;
            }
            i = (i + 1) & mask;
        }
        if (size >= maxSize) {
            overflowed = true;
            return;
        }
        t[i] = o;
        size++;
        if (size * 2 > t.length) {
            rehash(t.length * 2);
        }
    }

    public synchronized boolean contains(Object o) {
        Object[] t = table;
        int mask = t.length - 1;
        int i = mix(System.identityHashCode(o)) & mask;
        while (true) {
            Object cur = t[i];
            if (cur == null) {
                return false;
            }
            if (cur == o) {
                return true;
            }
            i = (i + 1) & mask;
        }
    }

    public synchronized int size() {
        return size;
    }

    public synchronized boolean overflowed() {
        return overflowed;
    }

    /**
     * Passes every marked object to {@code sink} and clears the set. Returns true if the set had
     * overflowed (the caller must then treat everything as dirty).
     */
    public synchronized boolean drain(Consumer<Object> sink) {
        Object[] t = table;
        for (int i = 0; i < t.length; i++) {
            Object o = t[i];
            if (o != null) {
                t[i] = null;
                sink.accept(o);
            }
        }
        boolean of = overflowed;
        size = 0;
        overflowed = false;
        return of;
    }

    public synchronized void clear() {
        java.util.Arrays.fill(table, null);
        size = 0;
        overflowed = false;
    }

    private void rehash(int newLen) {
        Object[] old = table;
        Object[] t = new Object[newLen];
        int mask = newLen - 1;
        for (Object o : old) {
            if (o != null) {
                int i = mix(System.identityHashCode(o)) & mask;
                while (t[i] != null) {
                    i = (i + 1) & mask;
                }
                t[i] = o;
            }
        }
        table = t;
    }

    static int mix(int h) {
        h *= 0x9E3779B9;
        return h ^ (h >>> 16);
    }
}
