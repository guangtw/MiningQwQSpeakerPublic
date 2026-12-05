package com.example.audio.soundfield.propagation;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WallTransmissionTest {
    @Test
    public void oneBlockMaterialsHaveNaturalTransmissionOrdering() {
        WallTransmission.Params diamond = evaluate("diamond_block", "metal", room(2.2f));
        WallTransmission.Params stone = evaluate("stone", "stone", room(2.2f));
        WallTransmission.Params wood = evaluate("oak_planks", "wood", room(2.2f));
        WallTransmission.Params wool = evaluate("white_wool", "wool", room(2.2f));

        assertTrue(diamond.lowGain() < stone.lowGain());
        assertTrue("stone low=" + stone.lowGain(),
                stone.lowGain() >= 0.35f && stone.lowGain() <= 0.50f);
        assertTrue(wood.lowGain() > stone.lowGain());
        assertTrue(wool.lowGain() > wood.lowGain());
        assertTrue(wool.midGain() < wool.lowGain() * 0.40f);
        assertTrue(diamond.midGain() < stone.midGain());
    }

    @Test
    public void mixedAndLongerWallsMonotonicallyReduceEveryBand() {
        AcousticMaterial wood = MaterialTable.ofNames("oak_planks", "wood");
        AcousticMaterial stone = MaterialTable.ofNames("stone", "stone");
        OcclusionAccumulator one = new OcclusionAccumulator();
        one.add(wood, 1f);
        OcclusionAccumulator mixed = new OcclusionAccumulator();
        mixed.add(wood, 1f);
        mixed.add(stone, 1f);

        WallTransmission.Params a = WallTransmission.evaluate(one.build(), room(1.5f));
        WallTransmission.Params b = WallTransmission.evaluate(mixed.build(), room(1.5f));
        assertTrue(b.lowGain() <= a.lowGain());
        assertTrue(b.midGain() <= a.midGain());
        assertTrue(b.cutoffHz() <= a.cutoffHz());
    }

    @Test
    public void longRtPreservesMoreOccludedDiffuseField() {
        OcclusionPath wall = path("stone", "stone", 1f);
        float shortSend = WallTransmission.evaluate(wall, room(0.35f)).diffuseScale();
        float longSend = WallTransmission.evaluate(wall, room(3.5f)).diffuseScale();

        assertTrue("short=" + shortSend + " long=" + longSend,
                longSend > shortSend + 0.20f);
    }

    @Test
    public void clearAndInvalidPathsAreSafeAndFinite() {
        assertFalse(WallTransmission.evaluate(OcclusionPath.clear(), room(2f)).occluded());
        assertFalse(WallTransmission.evaluate(null, room(2f)).occluded());
        OcclusionPath invalid = new OcclusionPath(
                true, Float.NaN, Float.NaN, Float.POSITIVE_INFINITY,
                -1f, Float.NaN, null);
        WallTransmission.Params params = WallTransmission.evaluate(invalid, null);
        assertFalse(params.occluded());
        assertTrue(Float.isFinite(params.lowGain()));
        assertTrue(Float.isFinite(params.midGain()));
        assertTrue(Float.isFinite(params.cutoffHz()));
        assertTrue(Float.isFinite(params.diffuseScale()));
    }

    private static WallTransmission.Params evaluate(
            String blockPath, String soundPath, RoomEstimate room) {
        return WallTransmission.evaluate(path(blockPath, soundPath, 1f), room);
    }

    private static OcclusionPath path(String blockPath, String soundPath, float length) {
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        accumulator.add(MaterialTable.ofNames(blockPath, soundPath), length);
        return accumulator.build();
    }

    private static RoomEstimate room(float rt) {
        RoomEstimate room = new RoomEstimate();
        room.valid = true;
        room.rt60 = rt;
        room.hitDensity = 0.9f;
        room.openSpace = 0.05f;
        return room;
    }
}
