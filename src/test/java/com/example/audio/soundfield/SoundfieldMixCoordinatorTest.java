package com.example.audio.soundfield;

import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.*;

public class SoundfieldMixCoordinatorTest {
    private static final BlockPos A = new BlockPos(1, 2, 3);
    private static final BlockPos B = new BlockPos(20, 2, 3);

    @Test
    public void independentQueuesNeverRepeatTheLastChunk() {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(48_000f, 2048);
        var a = mix.open(A, 48_000f);
        var b = mix.open(B, 48_000f);
        mix.submit(a, constant(1024, (short) 8_000), 1024, Set.of(A));
        mix.submit(b, constant(16, (short) 12_000), 16, Set.of(B));
        assertEquals(2, mix.render(16).size());
        var next = mix.render(256);
        assertEquals(2, next.size());
        SoundfieldRenderer.PcmBus bBus = next.stream().filter(bus -> bus.voices.contains(B)).findFirst().orElseThrow();
        assertEquals(0, sample(bBus.pcm, 255));
        assertTrue(Math.abs(sample(next.stream().filter(bus -> bus.voices.contains(A)).findFirst().orElseThrow().pcm, 255)) > 1000);
    }

    @Test
    public void closingAnOldHandleCannotReleaseItsReplacement() {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(48_000f, 128);
        var first = mix.open(A, 48_000f);
        var other = mix.open(B, 48_000f);
        var replacement = mix.open(A, 48_000f);
        mix.close(first);
        assertEquals(2, mix.activeCount());
        mix.submit(first, constant(16, (short) 5_000), 16, Set.of(A));
        mix.submit(other, constant(16, (short) 7_000), 16, Set.of(B));
        mix.submit(replacement, constant(16, (short) 9_000), 16, Set.of(A));
        assertEquals(2, mix.render(16).size());
        mix.close(other);
        assertEquals(1, mix.activeCount());
        mix.close(replacement);
        mix.close(replacement);
        assertEquals(0, mix.activeCount());
    }

    @Test
    public void pauseAndOverflowDoNotReplayOldAudio() {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(48_000f, 32);
        var handle = mix.open(A, 48_000f);
        mix.submit(handle, constant(32, (short) -7_000), 32, Set.of(A));
        mix.submit(handle, constant(32, (short) 7_000), 32, Set.of(A));
        assertTrue(sample(mix.render(16).get(0).pcm, 15) > 0);
        mix.pause(handle);
        assertTrue(mix.render(16).isEmpty());
        mix.resume(handle);
        mix.submit(handle, constant(16, (short) 10_000), 16, Set.of(A));
        assertEquals(1, mix.render(16).size());
        assertEquals(0, sample(mix.render(256).get(0).pcm, 255));
    }

    @Test
    public void fortyFourOneToFortyEightKeepsPitchAndContinuity() {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(48_000f, 50_000);
        var handle = mix.open(A, 44_100f);
        byte[] tone = new byte[44_100 * 4];
        for (int i = 0; i < 44_100; i++) {
            short v = (short) Math.round(12_000 * Math.sin(2 * Math.PI * 1_000 * i / 44_100.0));
            write(tone, i, v);
        }
        mix.submit(handle, tone, 44_100, Set.of(A));
        int crossings = 0;
        int previous = 0;
        for (int block = 0; block < 93; block++) {
            byte[] pcm = mix.render(512).get(0).pcm;
            for (int i = 0; i < 512; i++) {
                int value = sample(pcm, i);
                if (previous <= 0 && value > 0) crossings++;
                previous = value;
            }
        }
        assertTrue("crossings=" + crossings, crossings >= 985 && crossings <= 1000);
    }

    @Test
    public void fortyEightToFortyFourOneKeepsPitch() {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(44_100f, 50_000);
        var handle = mix.open(A, 48_000f);
        byte[] tone = new byte[48_000 * 4];
        for (int i = 0; i < 48_000; i++) {
            short value = (short) Math.round(12_000 * Math.sin(2 * Math.PI * 1_000 * i / 48_000.0));
            write(tone, i, value);
        }
        mix.submit(handle, tone, 48_000, Set.of(A));
        int crossings = 0;
        int previous = 0;
        for (int block = 0; block < 86; block++) {
            byte[] pcm = mix.render(512).get(0).pcm;
            for (int i = 0; i < 512; i++) {
                int value = sample(pcm, i);
                if (previous <= 0 && value > 0) crossings++;
                previous = value;
            }
        }
        assertTrue("crossings=" + crossings, crossings >= 985 && crossings <= 1000);
    }

    @Test
    public void downsamplingSuppressesOutOfBandEnergy() {
        double passband = resampledRms(1_000);
        double rejected = resampledRms(23_000);
        assertTrue("alias ratio=" + rejected / passband, rejected < passband * 0.03);
    }

    private static double resampledRms(int frequency) {
        SoundfieldMixCoordinator mix = new SoundfieldMixCoordinator(44_100f, 50_000);
        var handle = mix.open(A, 48_000f);
        byte[] tone = new byte[48_000 * 4];
        for (int i = 0; i < 48_000; i++) {
            short value = (short) Math.round(12_000 * Math.sin(
                    2 * Math.PI * frequency * i / 48_000.0));
            write(tone, i, value);
        }
        mix.submit(handle, tone, 48_000, Set.of(A));
        double sum = 0;
        long count = 0;
        for (int block = 0; block < 80; block++) {
            byte[] pcm = mix.render(512).get(0).pcm;
            if (block < 3) continue;
            for (int i = 0; i < 512; i++) {
                double value = sample(pcm, i) / 32768.0;
                sum += value * value;
                count++;
            }
        }
        return Math.sqrt(sum / count);
    }

    private static byte[] constant(int frames, short value) {
        byte[] pcm = new byte[frames * 4];
        for (int i = 0; i < frames; i++) write(pcm, i, value);
        return pcm;
    }

    private static void write(byte[] pcm, int frame, short value) {
        int offset = frame * 4;
        pcm[offset] = pcm[offset + 2] = (byte) value;
        pcm[offset + 1] = pcm[offset + 3] = (byte) (value >>> 8);
    }

    private static short sample(byte[] pcm, int frame) {
        int offset = frame * 4;
        return (short) ((pcm[offset] & 255) | (pcm[offset + 1] << 8));
    }
}
