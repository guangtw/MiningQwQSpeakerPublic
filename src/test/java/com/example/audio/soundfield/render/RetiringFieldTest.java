package com.example.audio.soundfield.render;

import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.propagation.RoomEstimate;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.Arrays;
import java.util.Objects;

import static org.junit.Assert.*;

/** A programme can disappear while others keep the shared audio device running. */
public class RetiringFieldTest {
    private static final int RATE = 48000, BLOCK = 480;
    private final byte[] sound = new byte[BLOCK * 2];
    private final RoomEstimate room = new RoomEstimate();

    public RetiringFieldTest() {
        room.valid = room.tracedEnergy = true;
        room.rt60 = 3;
        room.lateRefGain = .8f;
        for (int i = 0; i < BLOCK; i++) {
            int sample = (int) (8192 * Math.sin(2 * Math.PI * 500 * i / RATE));
            sound[2*i] = (byte) sample;
            sound[2*i+1] = (byte) (sample >> 8);
        }
    }

    private ConcertFieldRenderer play(boolean natural) {
        var field = new ConcertFieldRenderer(SoundfieldConfig.defaults(natural), RATE, 1);
        for (int i = 0; i < 3; i++) {
            var p = new ParameterBank.RadiatorParams();
            p.pos = new BlockPos(i, 0, 0);
            p.active = true;
            p.reverbSend = .7f;
            p.volume01 = .35f;
            p.range = 48;
            field.routed.add(p);
        }
        field.pcm = sound;
        for (int i = 0; i < 60; i++) field.render(room, BLOCK, null);
        return field;
    }

    private int allocated(ConcertFieldRenderer field) throws Exception {
        var voices = ConcertFieldRenderer.class.getDeclaredField("voices");
        voices.setAccessible(true);
        return (int) Arrays.stream((Object[]) voices.get(field)).filter(Objects::nonNull).count();
    }

    @Test public void freesCabinetHistoriesAfterFadingWhileTheRoomStillRings() throws Exception {
        var field = play(true);
        var speaker = field.routed.getFirst();
        assertTrue(field.debugDirectRms() > .001f);
        assertTrue(field.debugLateRoomRms() > .00001f);
        field.routed.clear();
        field.pcm = null;
        field.render(room, BLOCK, null);
        assertEquals("allow the cabinets to fade", 3, allocated(field));
        for (int i = 0; i < 60; i++) field.render(room, BLOCK, null);
        assertTrue("preserve the FDN", field.debugLateRoomRms() > .000001f);
        assertEquals("released history", 0, allocated(field));
        field.routed.add(speaker);
        field.pcm = new byte[sound.length];
        field.render(room, BLOCK, null);
        assertEquals("rebind only the requested cabinet", 1, allocated(field));
        assertEquals(0, field.debugDirectRms(), 0);
    }

    @Test public void poolsSlotsDuringPlaybackAndDropsAlreadyIdleOnesAtDeparture() throws Exception {
        var field = play(true);
        field.routed.removeLast();
        for (int i = 0; i < 80; i++) field.render(room, BLOCK, null);
        assertEquals(3, allocated(field));
        field.routed.clear();
        field.pcm = null;
        field.render(room, BLOCK, null);
        assertEquals(2, allocated(field));
    }

    @Test public void legacyRendererKeepsItsOriginalVoicePool() throws Exception {
        var field = play(false);
        field.routed.clear();
        field.pcm = null;
        for (int i = 0; i < 100; i++) field.render(room, BLOCK, null);
        assertEquals(3, allocated(field));
    }
}
