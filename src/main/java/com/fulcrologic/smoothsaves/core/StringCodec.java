package com.fulcrologic.smoothsaves.core;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * The save-file string encoding of {@code GameWindow.WriteString(ByteBuffer, String)} /
 * {@code ReadString(ByteBuffer)} (build 42.23, {@code GameWindow.StringUTF}): a big-endian
 * {@code short} byte length followed by UTF-8 bytes. Malformed input (lone surrogates) is replaced,
 * as the game's encoder uses {@code CodingErrorAction.REPLACE}. {@code null} and the empty string
 * are both written as a single {@code short 0}; any length {@code <= 0} reads back as {@code ""}.
 */
public final class StringCodec {
    private StringCodec() {
    }

    private static final ThreadLocal<CharsetEncoder> ENCODER = ThreadLocal.withInitial(() ->
            StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE));
    private static final ThreadLocal<CharsetDecoder> DECODER = ThreadLocal.withInitial(() ->
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE));

    /** The bytes that follow the length prefix for {@code s} (empty for null/empty). */
    public static byte[] encode(String s) {
        if (s == null || s.isEmpty()) {
            return new byte[0];
        }
        try {
            CharsetEncoder ce = ENCODER.get();
            ce.reset();
            ByteBuffer bb = ce.encode(CharBuffer.wrap(s));
            byte[] out = new byte[bb.remaining()];
            bb.get(out);
            return out;
        } catch (CharacterCodingException e) {
            // Cannot happen with REPLACE actions.
            throw new IllegalStateException(e);
        }
    }

    /** Writes {@code s} exactly as {@code GameWindow.WriteString(ByteBuffer, String)} does. */
    public static void write(ByteBuffer out, String s) {
        byte[] b = encode(s);
        out.putShort((short) b.length);
        out.put(b);
    }

    /** Writes pre-encoded bytes with their length prefix. */
    public static void writeEncoded(ByteBuffer out, byte[] encoded) {
        out.putShort((short) encoded.length);
        out.put(encoded);
    }

    /** Number of bytes {@link #write} produces for {@code s}. */
    public static int encodedSize(String s) {
        return 2 + encode(s).length;
    }

    /** Reads a string as {@code GameWindow.ReadString(ByteBuffer)} does. */
    public static String read(ByteBuffer in) {
        int n = in.getShort();
        if (n <= 0) {
            return "";
        }
        ByteBuffer slice = in.slice(in.position(), n);
        in.position(in.position() + n);
        try {
            CharsetDecoder cd = DECODER.get();
            cd.reset();
            return cd.decode(slice).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Skips one encoded string and returns its total size including the prefix. */
    public static int skip(ByteBuffer in) {
        int n = in.getShort();
        if (n > 0) {
            in.position(in.position() + n);
            return 2 + n;
        }
        return 2;
    }
}
