package com.example.audio.soundfield.render;

import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.propagation.RoomEstimate;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/** The calibration knob delays the programme once, before the direct and room split. */
public class SpeakerAlignmentTest {
    private static final int RATE = 48_000;
    private static final int BLOCK = 480;

    private final ParameterBank.RadiatorParams speaker = new ParameterBank.RadiatorParams();
    private final ConcertFieldRenderer field = new ConcertFieldRenderer(SoundfieldConfig.defaults(true), RATE, 1);
    private final RoomEstimate room = new RoomEstimate();

    public SpeakerAlignmentTest() {
        room.valid = room.tracedEnergy = true;
        room.lateRefGain = 0.4f;
        speaker.pos = BlockPos.ORIGIN;
        speaker.volume01 = 0.16f;
        speaker.range = 48;
        speaker.active = true;
        field.routed.add(speaker);
        field.pcm = new byte[BLOCK * 2];
    }

    @Test public void calibratedSpeakerIsSilentBeforeItsFirstArrival() {
        speaker.fixedDelayMs = 37;
        checkArrival(1776);
    }

    @Test public void fallbackAndMaximumDelayReachTheSameDirectAndRoomBranches() {
        speaker.delayMs = 500;
        checkArrival(24000);
    }

    @Test public void highRateCalibrationDoesNotHitTheOld65536FrameCeiling() {
        int rate = 192000;
        var highRate = new ConcertFieldRenderer(SoundfieldConfig.defaults(true), rate, 1);
        speaker.fixedDelayMs = 500;
        highRate.routed.add(speaker);
        highRate.pcm = field.pcm;
        int first = -1;
        for (int b = 0; b <= rate / (2 * BLOCK); b++) {
            fillTone(b);
            highRate.render(room, BLOCK, null);
            for (int i = 0; i < BLOCK; i++) {
                if (first < 0 && highRate.wetSend()[i] != 0) first = b * BLOCK + i;
            }
        }
        assertEquals(rate / 2, first);
    }

    @Test public void reusedSlotDoesNotInheritTheOldCabinetsDelay() {
        speaker.fixedDelayMs = 8;
        for (int b = 0; b < 120; b++) field.render(room, BLOCK, null);
        field.routed.clear();
        for (int b = 0; b < 120; b++) field.render(room, BLOCK, null);
        speaker.fixedDelayMs = 0;
        speaker.pos = new BlockPos(1, 0, 0);
        field.routed.add(speaker);
        checkArrival(1);
    }

    private void checkArrival(int expected) {
        int firstDirect = -1, firstWet = -1;
        for (int b = 0; b <= expected / BLOCK + 1; b++) {
            fillTone(b);
            field.render(room, BLOCK, null);
            for (int i = 0; i < BLOCK; i++) {
                if (firstDirect < 0 && field.dryL()[i] != 0) firstDirect = b * BLOCK + i;
                if (firstWet < 0 && field.wetSend()[i] != 0) firstWet = b * BLOCK + i;
            }
        }
        assertEquals("first output sample including the common one-sample ITD", expected + 1, firstDirect, 1);
        assertEquals("first send sample", expected, firstWet, 1);
    }

    @Test public void sustainedPitchIsStableDuringStartupAndAfterAnEdit() throws Exception {
        speaker.fixedDelayMs = 37;
        speaker.reverbSend = 0;
        ByteBuffer capture = ByteBuffer.allocate(250 * BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN);
        int[] cycles = new int[2];
        float previous = 0;
        for (int b = 0; b < 250; b++) {
            if (b == 125) speaker.fixedDelayMs = 0;
            fillTone(b);
            field.render(room, BLOCK, null);
            for (int i = 0; i < BLOCK; i++) {
                float sample = field.dryL()[i];
                assertTrue(Float.isFinite(sample));
                capture.putShort(pcm(sample)).putShort(pcm(field.dryR()[i]));
                if (b % 125 >= 25 && previous <= 0 && sample > 0) cycles[b / 125]++;
                previous = sample;
            }
        }
        String destination = System.getenv("MQ_AUDIO_CAPTURE");
        if (destination != null) {
            Path dir = Files.createDirectories(Path.of(destination));
            Files.write(dir.resolve("alignment.pcm"), capture.array());
        }
        assertEquals("440 Hz after binding", 440, cycles[0], 1);
        assertEquals("440 Hz after editing", 440, cycles[1], 1);
    }

    private static short pcm(float sample) {
        assertTrue(Float.isFinite(sample) && Math.abs(sample) < 1);
        return (short) Math.round(sample * 32767);
    }

    private void fillTone(int block) {
        for (int i = 0; i < BLOCK; i++) {
            int value = (int) (12000 * Math.cos(2 * Math.PI * 440 * (block * BLOCK + i) / RATE));
            field.pcm[i * 2] = (byte) value;
            field.pcm[i * 2 + 1] = (byte) (value >> 8);
        }
    }
}
