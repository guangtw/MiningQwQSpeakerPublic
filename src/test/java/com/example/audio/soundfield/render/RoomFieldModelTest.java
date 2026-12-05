package com.example.audio.soundfield.render;

import com.example.audio.soundfield.propagation.RoomEstimate;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RoomFieldModelTest {

    @Test
    public void enhancedSendUsesChannelShapeAndBound() {
        assertEquals(0f, RoomFieldModel.enhancedSend(0f), 0f);
        assertEquals(0.10f, RoomFieldModel.enhancedSend(0.01f), 1e-6f);
        assertEquals(0.50f, RoomFieldModel.enhancedSend(0.25f), 0f);
        assertEquals(1f, RoomFieldModel.enhancedSend(Float.POSITIVE_INFINITY), 0f);
    }

    @Test
    public void latePresenceUsesOpenAlPresetProductsAsRtAnchors() {
        RoomEstimate room = fullySupportedRoom();

        room.rt60 = 2.91f;
        assertEquals(0.3162f * 0.7063f, RoomFieldModel.latePresenceRatio(room), 1e-5f);

        room.rt60 = 3.92f;
        assertEquals(0.3162f * 0.9977f, RoomFieldModel.latePresenceRatio(room), 1e-5f);

        room.rt60 = 10.05f;
        assertEquals(0.3162f * 1.2560f, RoomFieldModel.latePresenceRatio(room), 1e-5f);
    }

    @Test
    public void latePresenceIsGatedByMeasuredRoomSupport() {
        RoomEstimate cave = fullySupportedRoom();
        cave.hitDensity = 0.39f;
        cave.openSpace = 0.26f;
        cave.meanFreePath = 26.3f;
        cave.rt60 = 3.22f;

        float ratio = RoomFieldModel.latePresenceRatio(cave);
        assertTrue("supplied cave ratio=" + ratio, ratio >= 0.17f && ratio <= 0.20f);

        RoomEstimate outdoors = fullySupportedRoom();
        outdoors.hitDensity = 0f;
        outdoors.openSpace = 1f;
        outdoors.rt60 = 0.35f;
        assertEquals(0f, RoomFieldModel.latePresenceRatio(outdoors), 1e-6f);
    }

    @Test
    public void coherentRadiatorsAreReducedToPowerSum() {
        assertEquals(0.5f, RoomFieldModel.powerNormalizedSum(0.5f, 1f, 1f), 1e-6f);
        assertEquals(1f, RoomFieldModel.powerNormalizedSum(2f, 4f, 4f), 1e-6f);
        assertEquals(0f, RoomFieldModel.powerNormalizedSum(Float.NaN, 1f, 1f), 0f);
    }

    @Test
    public void occludedSlapFollowsMeasuredWallTransmission() {
        assertEquals(1f, RoomFieldModel.slapOcclusionCoupling(0f, 0.445f, 0.259f), 0f);
        assertEquals((float) Math.sqrt(0.445f * 0.259f),
                RoomFieldModel.slapOcclusionCoupling(1f, 0.445f, 0.259f), 1e-6f);
        assertEquals(1f, RoomFieldModel.slapOcclusionCoupling(Float.NaN, 0.1f, 0.1f), 0f);
    }

    private static RoomEstimate fullySupportedRoom() {
        RoomEstimate room = new RoomEstimate();
        room.valid = true;
        room.hitDensity = 1f;
        room.openSpace = 0f;
        room.meanFreePath = 30f;
        room.rt60 = 3f;
        return room;
    }
}
