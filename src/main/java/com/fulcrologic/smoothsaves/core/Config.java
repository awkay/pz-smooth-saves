package com.fulcrologic.smoothsaves.core;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * {@code ~/Zomboid/smoothsaves.properties}. Unknown or malformed values keep their defaults and
 * are reported in {@link #problems()}.
 */
public final class Config {
    public boolean meta = true;
    public boolean zones = true;
    public boolean fastWrites = true;
    public boolean check = false;
    public int checkEvery = 1;
    public long padBytes = 1L << 20;
    public int logEvery = 1;
    /** auto = memory-mapped on macOS (the tested platform), positional writes elsewhere; on; off. */
    public String mapping = "auto";
    /** Flush (fsync/msync) hot-save writes to storage on the World Streamer thread. */
    public boolean flush = true;

    private final List<String> problems = new ArrayList<>();

    public static final String DEFAULT_TEXT = """
            # Smooth Saves configuration. Delete this file to restore the defaults.
            # incremental map_meta.bin
            meta=on
            # incremental map_zone.bin
            zones=on
            # bulk + atomic write of the other hot-save files (ChunkSaveWorker.writeBufferToDisk)
            fastWrites=on
            # verification: after an incremental save, also run the game's full serialization and compare
            # (costs about as much as a vanilla save, so saves are not faster while it is on; turn on to verify a world)
            check=off
            # verify every Nth incremental save
            checkEvery=1
            # trailing zero padding kept after the data of the memory-mapped files
            padBytes=1048576
            # log a timing line every Nth save (0 = only problems)
            logEvery=1
            # how map_meta.bin / map_zone.bin are patched: auto (memory-mapped on macOS, positional
            # writes elsewhere), on (always mapped), off (always positional writes)
            mapping=auto
            # flush hot-save writes to storage (fsync/msync) on the World Streamer thread, never the main thread;
            # off = like the game, which never flushes (a power loss may lose the last seconds of saves)
            flush=on
            """;

    public List<String> problems() {
        return problems;
    }

    /** Reads {@code file}, creating it with defaults if it does not exist. Never throws. */
    public static Config loadOrCreate(Path file) {
        Config c = new Config();
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT_TEXT, StandardCharsets.UTF_8);
                return c;
            }
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(r);
            }
            c.apply(p);
        } catch (IOException | RuntimeException e) {
            c.problems.add("could not read " + file + ": " + e);
        }
        return c;
    }

    public static Config fromText(String text) {
        Config c = new Config();
        Properties p = new Properties();
        try {
            p.load(new java.io.StringReader(text));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        c.apply(p);
        return c;
    }

    private void apply(Properties p) {
        for (String key : p.stringPropertyNames()) {
            String raw = p.getProperty(key);
            // Properties keeps inline "# comments" as part of the value; strip them.
            int hash = raw.indexOf('#');
            String v = (hash >= 0 ? raw.substring(0, hash) : raw).trim();
            switch (key) {
                case "meta" -> meta = bool(key, v, meta);
                case "zones" -> zones = bool(key, v, zones);
                case "fastWrites" -> fastWrites = bool(key, v, fastWrites);
                case "check" -> check = bool(key, v, check);
                case "checkEvery" -> checkEvery = (int) num(key, v, checkEvery, 1, Integer.MAX_VALUE);
                case "padBytes" -> padBytes = num(key, v, padBytes, 0, 1L << 30);
                case "logEvery" -> logEvery = (int) num(key, v, logEvery, 0, Integer.MAX_VALUE);
                case "flush" -> flush = bool(key, v, flush);
                case "mapping" -> {
                    String m = v.toLowerCase(Locale.ROOT);
                    if (m.equals("auto") || m.equals("on") || m.equals("off")) {
                        mapping = m;
                    } else {
                        problems.add("mapping='" + v + "' is not auto/on/off; using " + mapping);
                    }
                }
                default -> problems.add("unknown key '" + key + "' ignored");
            }
        }
    }

    private boolean bool(String key, String v, boolean def) {
        switch (v.toLowerCase(Locale.ROOT)) {
            case "on", "true", "yes", "1":
                return true;
            case "off", "false", "no", "0":
                return false;
            default:
                problems.add(key + "='" + v + "' is not on/off; using " + (def ? "on" : "off"));
                return def;
        }
    }

    private long num(String key, String v, long def, long min, long max) {
        try {
            long n = Long.parseLong(v);
            if (n < min || n > max) {
                problems.add(key + "=" + n + " out of range [" + min + ", " + max + "]; using " + def);
                return def;
            }
            return n;
        } catch (NumberFormatException e) {
            problems.add(key + "='" + v + "' is not a number; using " + def);
            return def;
        }
    }

    @Override
    public String toString() {
        return "meta=" + onOff(meta) + " zones=" + onOff(zones) + " fastWrites=" + onOff(fastWrites)
                + " check=" + onOff(check) + " checkEvery=" + checkEvery + " padBytes=" + padBytes
                + " logEvery=" + logEvery + " mapping=" + mapping + " flush=" + onOff(flush);
    }

    private static String onOff(boolean b) {
        return b ? "on" : "off";
    }
}
