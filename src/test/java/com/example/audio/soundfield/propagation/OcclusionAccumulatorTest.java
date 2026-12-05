package com.example.audio.soundfield.propagation;

import org.junit.Test;

import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.DENSE_CRYSTAL;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.NEUTRAL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OcclusionAccumulatorTest {
    @Test
    public void oneBlockProfilesKeepPhysicalBandAndMaterialOrdering() {
        OcclusionPath stone = path("stone", "stone", 1f);
        OcclusionPath wood = path("oak_planks", "wood", 1f);
        OcclusionPath wool = path("white_wool", "wool", 1f);
        OcclusionPath diamond = path("diamond_block", "metal", 1f);

        assertTrue(stone.lowDepth() > wood.lowDepth());
        assertTrue(diamond.lowDepth() > stone.lowDepth());
        assertTrue(wool.lowDepth() < wood.lowDepth());
        assertTrue(wool.midDepth() > wool.lowDepth() * 4f);
        assertEquals(DENSE_CRYSTAL, diamond.dominantFamily());
    }

    @Test
    public void addingASecondMaterialNeverReducesLoss() {
        OcclusionAccumulator woodOnly = new OcclusionAccumulator();
        woodOnly.add(MaterialTable.ofNames("oak_planks", "wood"), 1f);
        OcclusionPath wood = woodOnly.build();

        OcclusionAccumulator mixed = new OcclusionAccumulator();
        mixed.add(MaterialTable.ofNames("oak_planks", "wood"), 1f);
        mixed.add(MaterialTable.ofNames("stone", "stone"), 1f);
        OcclusionPath woodAndStone = mixed.build();

        assertTrue(woodAndStone.solidLength() >= wood.solidLength());
        assertTrue(woodAndStone.lowDepth() >= wood.lowDepth());
        assertTrue(woodAndStone.midDepth() >= wood.midDepth());
        assertTrue(woodAndStone.highDepth() >= wood.highDepth());
        assertTrue(woodAndStone.absorptionDepth() >= wood.absorptionDepth());
    }

    @Test
    public void invalidAndNonPositiveLengthsAreIgnored() {
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        AcousticMaterial stone = MaterialTable.ofNames("stone", "stone");
        accumulator.add(stone, 0f);
        accumulator.add(stone, -1f);
        accumulator.add(stone, Float.NaN);
        accumulator.add(stone, Float.POSITIVE_INFINITY);

        assertEquals(OcclusionPath.clear(), accumulator.build());
    }

    @Test
    public void largeLossSaturatesAtFiniteBounds() {
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        accumulator.add(MaterialTable.ofNames("diamond_block", "metal"), 100f);
        OcclusionPath path = accumulator.build();

        assertTrue(accumulator.isSaturated());
        assertEquals(12f, path.solidLength(), 0f);
        assertEquals(8f, path.lowDepth(), 0f);
        assertEquals(8f, path.midDepth(), 0f);
        assertEquals(8f, path.highDepth(), 0f);
        assertEquals(2f, path.absorptionDepth(), 0f);
    }

    @Test
    public void segmentOrderIsCommutativeForAggregates() {
        AcousticMaterial wood = MaterialTable.ofNames("oak_planks", "wood");
        AcousticMaterial stone = MaterialTable.ofNames("stone", "stone");
        OcclusionAccumulator first = new OcclusionAccumulator();
        first.add(wood, 0.75f);
        first.add(stone, 0.40f);
        OcclusionAccumulator second = new OcclusionAccumulator();
        second.add(stone, 0.40f);
        second.add(wood, 0.75f);

        OcclusionPath a = first.build();
        OcclusionPath b = second.build();
        assertEquals(a.solidLength(), b.solidLength(), 0f);
        assertEquals(a.lowDepth(), b.lowDepth(), 0f);
        assertEquals(a.midDepth(), b.midDepth(), 0f);
        assertEquals(a.highDepth(), b.highDepth(), 0f);
        assertEquals(a.absorptionDepth(), b.absorptionDepth(), 0f);
    }

    @Test
    public void emptyInputIsClear() {
        OcclusionPath path = new OcclusionAccumulator().build();

        assertFalse(path.occluded());
        assertEquals(0f, path.solidLength(), 0f);
        assertEquals(0f, path.lowDepth(), 0f);
        assertEquals(0f, path.midDepth(), 0f);
        assertEquals(0f, path.highDepth(), 0f);
        assertEquals(0f, path.absorptionDepth(), 0f);
        assertEquals(NEUTRAL, path.dominantFamily());
    }

    private static OcclusionPath path(String blockPath, String soundPath, float length) {
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        accumulator.add(MaterialTable.ofNames(blockPath, soundPath), length);
        return accumulator.build();
    }
}
