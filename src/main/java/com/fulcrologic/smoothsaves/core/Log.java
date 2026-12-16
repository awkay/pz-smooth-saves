package com.fulcrologic.smoothsaves.core;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.function.Consumer;

/** All output goes through here, prefixed {@code [SmoothSaves]} (lands in ~/Zomboid/console.txt). */
public final class Log {
    private Log() {
    }

    public static final String PREFIX = "[SmoothSaves] ";
    private static volatile Consumer<String> sink = System.out::println;

    /** Tests replace the sink to capture lines. */
    public static void setSink(Consumer<String> s) {
        sink = s == null ? System.out::println : s;
    }

    public static void info(String msg) {
        sink.accept(PREFIX + msg);
    }

    public static void warn(String msg) {
        sink.accept(PREFIX + "WARN " + msg);
    }

    public static void warn(String msg, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        sink.accept(PREFIX + "WARN " + msg + ": " + t + "\n" + sw);
    }

    public static String ms(long nanos) {
        double ms = nanos / 1_000_000.0;
        if (ms < 10) {
            return String.format("%.2fms", ms);
        }
        return String.format("%.0fms", ms);
    }

    public static String bytes(long n) {
        if (n < 1024) {
            return n + "B";
        }
        if (n < 1024 * 1024) {
            return String.format("%.1fKB", n / 1024.0);
        }
        return String.format("%.1fMB", n / (1024.0 * 1024.0));
    }
}
