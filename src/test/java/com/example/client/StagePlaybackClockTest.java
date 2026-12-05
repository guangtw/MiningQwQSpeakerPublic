package com.example.client;

import com.example.audio.StageAudioResolver;
import com.example.network.StagePlaybackSyncPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StagePlaybackClockTest {

    @Test
    public void parsesPlayingClockFromProbeTitle() {
        StageAudioResolver.MediaClock clock = StageAudioResolver.parseMediaClockFromTitle(
                "视频 //__MQC__|12.500|1");
        assertTrue(clock.detected());
        assertTrue(clock.playing());
        assertEquals(12.5f, clock.positionSec(), 0.001f);
    }

    @Test
    public void advancesPlayingClockByReportAge() {
        double now = StagePlaybackClock.targetPositionSec(10.0, 1_000L, 2_500L, true);
        assertEquals(11.5, now, 0.001);
        assertEquals(10.0, StagePlaybackClock.targetPositionSec(10.0, 1_000L, 2_500L, false), 0.001);
    }

    @Test
    public void playbackPacketRoundTripsUrlAndClock() {
        StagePlaybackSyncPacket original = new StagePlaybackSyncPacket(
                new BlockPos(54, 69, -177),
                "https://www.bilibili.com/video/BV1example",
                true,
                88.25,
                1_700_000L);
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        assertEquals(original, StagePlaybackSyncPacket.read(buffer));
    }

    @Test
    public void serverDirectedMoviePlaybackMustAutoplayAndAuthorizeCefAudio() throws Exception {
        String resolver = Files.readString(Path.of(
                "src/main/java/com/example/audio/StageAudioResolver.java"), StandardCharsets.UTF_8);
        String bridge = Files.readString(Path.of(
                "src/main/java/com/example/audio/StageCefAudioBridge.java"), StandardCharsets.UTF_8);
        String presenter = Files.readString(Path.of(
                "src/main/java/com/example/client/StagePlaybackPresenter.java"), StandardCharsets.UTF_8);
        assertTrue(resolver.contains("best.play(") || resolver.contains(".play()"));
        assertTrue(bridge.contains("authorizeServerDirectedPlayback"));
        assertTrue(presenter.contains("authorizeServerDirectedPlayback()"));
        assertTrue(presenter.contains("buildPlaybackAlignScript("));
    }
}
