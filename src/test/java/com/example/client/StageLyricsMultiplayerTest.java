package com.example.client;

import com.example.audio.LyricData;
import com.example.network.StageLyricsSyncPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StageLyricsMultiplayerTest {

    @Test
    public void packetLyricsWinOverAFailedLocalFetch() {
        LyricData fetched = LyricData.empty("1882292939", "180度", "");
        LyricData resolved = StageLyricsPresenter.resolveLyricPayload(
                "1882292939",
                "180度",
                "artist",
                "[00:01.00]第一行\n[00:02.00]第二行",
                "",
                fetched);

        assertFalse(resolved.isEmpty());
        assertEquals(2, resolved.lines.size());
        assertEquals("第一行", resolved.lines.get(0).text);
    }

    @Test
    public void emptyPacketLyricsKeepFetchedPayload() {
        LyricData fetched = LyricData.fromLrc(
                "1882292939",
                "180度",
                "",
                "[00:01.00]本地行",
                "");
        LyricData resolved = StageLyricsPresenter.resolveLyricPayload(
                "1882292939", "180度", "", "", "", fetched);
        assertEquals("本地行", resolved.lines.get(0).text);
    }

    @Test
    public void lyricsPacketRoundTripsLrcBodyForPeers() {
        StageLyricsSyncPacket original = new StageLyricsSyncPacket(
                new BlockPos(47, 68, -179),
                "1882292939",
                "180度",
                "artist",
                1200L,
                240000L,
                true,
                99L,
                true,
                "[00:01.00]第一行",
                "[00:01.00]line one");
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        StageLyricsSyncPacket decoded = StageLyricsSyncPacket.read(buffer);
        assertEquals(original.lrc(), decoded.lrc());
        assertEquals(original.tlyric(), decoded.tlyric());
        assertTrue(decoded.active());
    }

    @Test
    public void joiningPlayerReceivesCurrentLyricsPacket() throws Exception {
        String console = Files.readString(Path.of(
                "src/main/java/com/example/block/MusicConsoleBlockEntity.java"), StandardCharsets.UTF_8);
        String join = methodBody(console, "public void syncPlaybackToPlayer(ServerPlayerEntity player)");
        assertTrue("late join must receive the current lyrics page, not only speaker audio",
                join.contains("StageLyricsSyncPacket.sendToPlayer("));
    }

    private static String methodBody(String source, String signature) {
        int signatureStart = source.indexOf(signature);
        assertTrue("missing method: " + signature, signatureStart >= 0);
        int bodyStart = source.indexOf('{', signatureStart + signature.length());
        int depth = 0;
        for (int i = bodyStart; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return source.substring(bodyStart + 1, i);
            }
        }
        throw new AssertionError("unterminated method body: " + signature);
    }
}
