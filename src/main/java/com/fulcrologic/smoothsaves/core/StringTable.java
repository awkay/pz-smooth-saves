package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The map_zone.bin string table in a stable order. {@code null} is treated as {@code ""}: both are
 * written as an empty string and both read back as {@code ""}, so a zone whose name is null is
 * normalized-equal to one named "". {@link #map()} still answers {@code get(null)} because the
 * game's {@code Zone.save(ByteBuffer, Map)} looks names up directly.
 */
public final class StringTable {
    private final List<String> strings;
    private final HashMap<String, Integer> index;

    private StringTable(List<String> strings) {
        this.strings = strings;
        this.index = new HashMap<>(Math.max(16, strings.size() * 2));
        for (int i = 0; i < strings.size(); i++) {
            index.putIfAbsent(strings.get(i), i);
        }
        Integer empty = index.get("");
        if (empty != null) {
            index.put(null, empty);
        }
    }

    static String norm(String s) {
        return s == null ? "" : s;
    }

    /** A table with exactly this order (duplicates allowed; lookups return the first). */
    public static StringTable of(List<String> order) {
        List<String> copy = new ArrayList<>(order.size());
        for (String s : order) {
            copy.add(norm(s));
        }
        return new StringTable(copy);
    }

    /**
     * Strings the game introduces at run time, pre-seeded so they never force a full write:
     * fishing zones are named with their catch count ({@code FishSchoolManager.catchFish}:
     * {@code String.valueOf(n + 1)}, reset to "0"), and fishing, grass-regrowth and street
     * navigation zones are registered with these names and types.
     */
    public static final List<String> DEFAULT_SEEDS;

    static {
        List<String> seeds = new ArrayList<>();
        seeds.add("");
        seeds.add("Fishing");
        seeds.add("GrassRegrowth");
        seeds.add("Nav");
        for (int i = 0; i <= 999; i++) {
            seeds.add(String.valueOf(i));
        }
        DEFAULT_SEEDS = List.copyOf(seeds);
    }

    /**
     * The stable order. Every string of {@code previous} keeps its index, used or not (the loader
     * maps index to string and ignores entries no zone refers to), then strings used by the zones
     * and not yet in the table follow in first-seen order (zone order; name, type, original name),
     * then any {@code seeds} not present. Strings are therefore only ever added during a session,
     * so a zone renamed to a string that was in use before, or to a seed, never forces a full
     * write. If that would exceed {@link ZoneFormat#MAX_STRINGS}, unused previous strings and
     * seeds are dropped first.
     *
     * @throws IllegalStateException if the strings in use alone exceed the game's limit
     */
    public static StringTable build(StringTable previous, ZoneSource src, List<String> seeds) {
        Set<String> used = new HashSet<>();
        List<String> firstSeen = new ArrayList<>();
        int n = src.zoneCount();
        for (int i = 0; i < n; i++) {
            addUsed(used, firstSeen, src.name(i));
            addUsed(used, firstSeen, src.type(i));
            addUsed(used, firstSeen, src.originalName(i));
        }
        List<String> order = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        if (previous != null) {
            for (String s : previous.strings) {
                if (placed.add(s)) {
                    order.add(s);
                }
            }
        }
        for (String s : firstSeen) {
            if (placed.add(s)) {
                order.add(s);
            }
        }
        for (String s : seeds) {
            String v = norm(s);
            if (placed.add(v)) {
                order.add(v);
            }
        }
        if (order.size() > ZoneFormat.MAX_STRINGS) {
            // Too many kept strings: fall back to the strings in use, in the same relative order.
            List<String> pruned = new ArrayList<>();
            for (String s : order) {
                if (used.contains(s)) {
                    pruned.add(s);
                }
            }
            order = pruned;
        }
        if (order.size() > ZoneFormat.MAX_STRINGS) {
            throw new IllegalStateException("zone string table too large: " + order.size());
        }
        return new StringTable(order);
    }

    /** {@link #build(StringTable, ZoneSource, List)} without seeds. */
    public static StringTable build(StringTable previous, ZoneSource src) {
        return build(previous, src, List.of());
    }

    private static void addUsed(Set<String> used, List<String> firstSeen, String s) {
        String v = norm(s);
        if (used.add(v)) {
            firstSeen.add(v);
        }
    }

    /** Index of {@code s} (null as ""), or -1 if absent. */
    public int indexOf(String s) {
        Integer i = index.get(norm(s));
        return i == null ? -1 : i;
    }

    public boolean contains(String s) {
        return index.containsKey(norm(s));
    }

    /** String to index map usable by {@code Zone.save(ByteBuffer, Map)}; do not modify. */
    public Map<String, Integer> map() {
        return index;
    }

    public List<String> strings() {
        return Collections.unmodifiableList(strings);
    }

    public int size() {
        return strings.size();
    }

    /** Bytes {@link #write} produces. */
    public int encodedSize() {
        int n = 4;
        for (String s : strings) {
            n += StringCodec.encodedSize(s);
        }
        return n;
    }

    /** Writes {@code int n} and the strings. */
    public void write(ByteBuffer out) {
        out.putInt(strings.size());
        for (String s : strings) {
            StringCodec.write(out, s);
        }
    }
}
