package com.fulcrologic.smoothsaves.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import zombie.GameWindow;

/**
 * GameWindow.WriteString / ReadString encoding: short byte length + UTF-8, REPLACE on malformed
 * input, null and "" as short 0. Compared byte for byte with the game's own implementation
 * (GameWindow from the installed jar) on random and edge-case strings.
 */
class StringCodecTest {

    static List<String> samples() {
        List<String> out = new ArrayList<>(List.of("", "a", "Forest", "RUSA_GunStore", "café", "日本語",
                "emoji 😀", "lone \ud800 surrogate", "lone low \udc00", "\u0000nul", "x".repeat(5000)));
        Random rnd = new Random(31);
        for (int i = 0; i < 2000; i++) {
            StringBuilder sb = new StringBuilder();
            int n = rnd.nextInt(40);
            for (int k = 0; k < n; k++) {
                sb.append((char) (rnd.nextInt(4) == 0 ? rnd.nextInt(0x10000) : 32 + rnd.nextInt(95)));
            }
            out.add(sb.toString());
        }
        return out;
    }

    @Test
    void matchesTheGamesWriteStringByteForByte() {
        for (String s : samples()) {
            ByteBuffer ours = ByteBuffer.allocate(40_000);
            ByteBuffer game = ByteBuffer.allocate(40_000);
            StringCodec.write(ours, s);
            GameWindow.WriteString(game, s);
            assertEquals(game.flip(), ours.flip(), "string " + s.codePoints().limit(10).boxed().toList());
            assertEquals(ours.limit(), StringCodec.encodedSize(s));
        }
        ByteBuffer ours = ByteBuffer.allocate(4);
        ByteBuffer game = ByteBuffer.allocate(4);
        StringCodec.write(ours, null);
        GameWindow.WriteString(game, null);
        assertEquals(game.flip(), ours.flip(), "null");
    }

    @Test
    void readsLikeTheGamesReadString() {
        for (String s : samples()) {
            ByteBuffer b = ByteBuffer.allocate(40_000);
            StringCodec.write(b, s);
            b.flip();
            String game = GameWindow.ReadString(b.duplicate());
            ByteBuffer in = b.duplicate();
            assertEquals(game, StringCodec.read(in));
            assertEquals(b.limit(), in.position());
            ByteBuffer sk = b.duplicate();
            assertEquals(b.limit(), StringCodec.skip(sk));
        }
    }
}
