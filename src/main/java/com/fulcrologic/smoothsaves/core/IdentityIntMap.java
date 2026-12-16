package com.fulcrologic.smoothsaves.core;

import java.util.Arrays;

/**
 * Object (by identity) to non-negative int map with open addressing over
 * {@code System.identityHashCode}. Keys are held in an {@code Object[]} so collisions of identity
 * hashes are resolved by reference comparison. Not thread-safe: built and used on the save thread.
 *
 * <p>Memory for n entries at load factor 0.5: two arrays of 2n..4n slots (int hashes are not kept;
 * the identity hash is recomputed on probe, which the JVM caches in the object header). For
 * 445,635 zones: 1,048,576 slots x (4-byte compressed reference + 4-byte int) = 8 MB.
 */
public final class IdentityIntMap {
    private Object[] keys;
    private int[] values;
    private int size;

    public IdentityIntMap(int expected) {
        int cap = Integer.highestOneBit(Math.max(16, expected * 2 - 1)) << 1;
        keys = new Object[cap];
        values = new int[cap];
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return keys.length;
    }

    /** Returns the value for {@code key}, or -1. */
    public int get(Object key) {
        Object[] k = keys;
        int mask = k.length - 1;
        int i = DirtySet.mix(System.identityHashCode(key)) & mask;
        while (true) {
            Object cur = k[i];
            if (cur == null) {
                return -1;
            }
            if (cur == key) {
                return values[i];
            }
            i = (i + 1) & mask;
        }
    }

    /** Associates {@code key} with {@code value} (value must be >= 0). Returns the previous value or -1. */
    public int put(Object key, int value) {
        if (key == null || value < 0) {
            throw new IllegalArgumentException("null key or negative value");
        }
        if ((size + 1) * 2 > keys.length) {
            rehash(keys.length * 2);
        }
        Object[] k = keys;
        int mask = k.length - 1;
        int i = DirtySet.mix(System.identityHashCode(key)) & mask;
        while (true) {
            Object cur = k[i];
            if (cur == null) {
                k[i] = key;
                values[i] = value;
                size++;
                return -1;
            }
            if (cur == key) {
                int old = values[i];
                values[i] = value;
                return old;
            }
            i = (i + 1) & mask;
        }
    }

    public void clear() {
        Arrays.fill(keys, null);
        size = 0;
    }

    private void rehash(int newCap) {
        Object[] ok = keys;
        int[] ov = values;
        keys = new Object[newCap];
        values = new int[newCap];
        int mask = newCap - 1;
        for (int j = 0; j < ok.length; j++) {
            Object key = ok[j];
            if (key != null) {
                int i = DirtySet.mix(System.identityHashCode(key)) & mask;
                while (keys[i] != null) {
                    i = (i + 1) & mask;
                }
                keys[i] = key;
                values[i] = ov[j];
            }
        }
    }
}
