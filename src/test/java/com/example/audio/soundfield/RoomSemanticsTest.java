package com.example.audio.soundfield;

import com.example.audio.soundfield.propagation.HitPoint;
import com.example.audio.soundfield.propagation.AcousticMaterial;
import com.example.audio.soundfield.propagation.MaterialTable;
import com.example.audio.soundfield.propagation.RoomAccumulator;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.RoomSemantics;
import com.example.audio.soundfield.render.ParameterBank;
import net.minecraft.util.math.Direction;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * P1：房间语义与合成命中回归（无 Minecraft 世界）。
 */
public class RoomSemanticsTest {

    @Test
    public void discreteReflectionDepthCapFallsWithRoomSize() {
        RoomEstimate small = new RoomEstimate();
        small.valid = true;
        small.meanFreePath = 8f;
        float smallDepth = RoomSemantics.limitDiscreteReflectionDepth(small, 0.8f);
        assertTrue(smallDepth >= 0.17f && smallDepth <= 0.2001f);

        RoomEstimate medium = new RoomEstimate();
        medium.valid = true;
        medium.meanFreePath = 30f;
        assertEquals(0.14f, RoomSemantics.limitDiscreteReflectionDepth(medium, 0.8f), 0.0001f);

        RoomEstimate large = new RoomEstimate();
        large.valid = true;
        large.meanFreePath = 52f;
        assertEquals(0.14f, RoomSemantics.limitDiscreteReflectionDepth(large, 0.8f), 0.0001f);
        assertEquals(0.12f, RoomSemantics.limitDiscreteReflectionDepth(large, 0.12f), 0.0001f);
        assertEquals(0f, RoomSemantics.limitDiscreteReflectionDepth(null, 0.8f), 0.0001f);
    }

    @Test
    public void discreteReflectionDepthRejectsNonFiniteMeanFreePath() {
        RoomEstimate room = new RoomEstimate();
        room.valid = true;

        room.meanFreePath = Float.NaN;
        assertEquals(0f, RoomSemantics.limitDiscreteReflectionDepth(room, 0.8f), 0f);
        room.meanFreePath = Float.POSITIVE_INFINITY;
        assertEquals(0f, RoomSemantics.limitDiscreteReflectionDepth(room, 0.8f), 0f);
        room.meanFreePath = Float.NEGATIVE_INFINITY;
        assertEquals(0f, RoomSemantics.limitDiscreteReflectionDepth(room, 0.8f), 0f);

        room.meanFreePath = 12f;
        assertTrue(RoomSemantics.limitDiscreteReflectionDepth(room, 0.8f) > 0.14f);
        room.meanFreePath = 48f;
        assertEquals(0.14f, RoomSemantics.limitDiscreteReflectionDepth(room, 0.8f), 0.0001f);
    }

    @Test
    public void outdoorishIsOutdoorDryButKeepsTinyWetFloor() {
        RoomEstimate r = RoomEstimate.outdoorish();
        assertTrue(RoomSemantics.isOutdoorDry(r));
        assertTrue(RoomSemantics.outdoorDryness(r) >= 0.85f);
        float wet = RoomSemantics.wetTarget(r, 0.85f);
        // 真平原：很低，但不要求严格 0（允许极弱气感）
        assertTrue("plains wet should be near-dry, got " + wet, wet < 0.07f);
        assertTrue("reverb send scale should be low outdoors, got "
                + RoomSemantics.reverbSendScale(r), RoomSemantics.reverbSendScale(r) <= 0.25f);
    }

    @Test
    public void largeCaveLikeEstimateIsNotOutdoorDry() {
        RoomEstimate r = new RoomEstimate();
        r.valid = true;
        r.openSpace = 0.25f;
        r.hitDensity = 0.55f;
        r.rt60 = 2.5f;
        r.meanFreePath = 28f;
        r.echoTime = 0.18f;
        r.echoDepth = 0.45f;
        r.earlyRefGain = 0.8f;
        r.lateRefGain = 2.5f;
        assertFalse(RoomSemantics.isOutdoorDry(r));
        assertTrue(RoomSemantics.outdoorDryness(r) < 0.45f);
        float wet = RoomSemantics.wetTarget(r, 0.85f);
        assertTrue("cave wet should be audible, got " + wet, wet >= 0.45f);
        float depth = RoomSemantics.echoDepthTarget(r);
        assertTrue("large cave discrete cue=" + depth, depth >= 0.08f && depth <= 0.1401f);
        assertTrue(RoomSemantics.reverbSendScale(r) > 0.7f);
    }

    @Test
    public void highOpenSpaceAloneDoesNotForceDryIfHitDenseAndLongRt() {
        // 误杀场景：open 高但 hit 与 RT 像大洞
        RoomEstimate r = new RoomEstimate();
        r.valid = true;
        r.openSpace = 0.95f;
        r.hitDensity = 0.5f;
        r.rt60 = 2.0f;
        r.meanFreePath = 20f;
        assertFalse(RoomSemantics.isOutdoorDry(r));
        assertTrue("dryness capped by dense hits + long RT, got "
                + RoomSemantics.outdoorDryness(r), RoomSemantics.outdoorDryness(r) <= 0.55f);
        assertTrue(RoomSemantics.wetTarget(r, 0.85f) >= 0.25f);
    }

    @Test
    public void largeLongRtCaveKeepsAudibleLateReverbOutput() {
        RoomEstimate cave = new RoomEstimate();
        cave.valid = true;
        cave.hitDensity = 0.39f;
        cave.openSpace = 0.26f;
        cave.rt60 = 3.22f;
        cave.meanFreePath = 26.3f;

        float gain = RoomSemantics.lateReverbOutputGain(cave, 0.42f);

        assertTrue("large-cave late gain=" + gain, gain >= 1.50f);
    }

    @Test
    public void lateReverbOutputBoostDoesNotWetUpSmallRoomsOrPlains() {
        RoomEstimate small = new RoomEstimate();
        small.valid = true;
        small.hitDensity = 0.75f;
        small.openSpace = 0.10f;
        small.rt60 = 0.65f;
        small.meanFreePath = 3.0f;

        float smallGain = RoomSemantics.lateReverbOutputGain(small, 0.42f);
        float plainsGain = RoomSemantics.lateReverbOutputGain(RoomEstimate.outdoorish(), 0.05f);
        assertTrue("small-room late gain=" + smallGain, smallGain <= 1.32f);
        assertTrue("plains late gain=" + plainsGain, plainsGain <= 1.08f);
    }

    @Test
    public void caveMouthKeepsAudibleWetLeak() {
        // 出洞口：较开阔，但仍有一定命中（崖壁/洞壁）
        RoomEstimate r = new RoomEstimate();
        r.valid = true;
        r.openSpace = 0.88f;
        r.hitDensity = 0.28f;
        r.rt60 = 1.1f;
        r.meanFreePath = 18f;
        r.echoDepth = 0.25f;
        r.earlyRefGain = 0.4f;
        r.lateRefGain = 1.2f;
        float wet = RoomSemantics.wetTarget(r, 0.85f);
        float send = RoomSemantics.reverbSendScale(r);
        assertTrue("mouth wet must remain audible, got " + wet, wet >= 0.12f);
        assertTrue("mouth send scale must not collapse, got " + send, send >= 0.25f);
        // 比洞内更干
        RoomEstimate cave = new RoomEstimate();
        cave.valid = true;
        cave.openSpace = 0.2f;
        cave.hitDensity = 0.6f;
        cave.rt60 = 2.2f;
        cave.meanFreePath = 24f;
        cave.lateRefGain = 2.0f;
        assertTrue(wet < RoomSemantics.wetTarget(cave, 0.85f));
    }

    @Test
    public void accumulatorLargeCaveHasLongEchoAndNotOutdoor() {
        // 模拟空旷石洞：首跳几乎全中、平均自由程大、二次反射间距大
        List<HitPoint> hits = new ArrayList<>();
        AcousticMaterial stone = reflectionMaterial(0.05f, 0.25f, 0.8f);
        int rays = 100;
        int firstHits = 190; // of 200 total ray passes
        int firstMisses = 10;
        double firstDistSum = 0;
        for (int i = 0; i < firstHits; i++) {
            float d = 22f + (i % 7);
            firstDistSum += d;
            // 首跳与二次反射分到 X/Z，且 bounce 间距大 → echoTime 可闻
            Direction face0 = (i % 2 == 0) ? Direction.NORTH : Direction.EAST;
            Direction face1 = (i % 2 == 0) ? Direction.SOUTH : Direction.WEST;
            hits.add(new HitPoint(0, i, 64, i, d, d, stone, face0));
            hits.add(new HitPoint(1, i + 1, 64, i + 1, d + 24f, 24f, stone, face1));
        }
        float[] dens = new float[]{0.3f};
        RoomEstimate room = RoomAccumulator.accumulate(
                hits, rays, 5, 64, false, 17f, 34f,
                firstMisses, firstHits, firstDistSum, dens);
        assertTrue(room.valid);
        assertTrue("mfp should be large, got " + room.meanFreePath, room.meanFreePath > 15f);
        assertTrue("echoTime should be hall-like, got " + room.echoTime, room.echoTime >= 0.10f);
        assertFalse("large cave must not be outdoorDry", RoomSemantics.isOutdoorDry(room));
        assertTrue("wet should be strong, got " + RoomSemantics.wetTarget(room, 0.85f),
                RoomSemantics.wetTarget(room, 0.85f) >= 0.4f);
    }

    @Test
    public void accumulatorMostlyMissLooksOutdoor() {
        List<HitPoint> hits = new ArrayList<>();
        AcousticMaterial dirt = reflectionMaterial(0.6f, 0.85f, 0.15f);
        // 极少命中（地面）
        hits.add(new HitPoint(0, 0, 0, 0, 40f, 40f, dirt, Direction.UP));
        float[] dens = new float[]{0.3f};
        RoomEstimate room = RoomAccumulator.accumulate(
                hits, 100, 5, 64, false, 17f, 34f,
                180, 20, 40.0 * 20, dens);
        // n=1 < 2 且 firstHitRate=0.1 → outdoorish
        assertTrue(RoomSemantics.isOutdoorDry(room) || room.openSpace > 0.7f);
        assertTrue(RoomSemantics.wetTarget(room, 0.85f) < 0.20f);
    }

    @Test
    public void accumulatorMegaCaveRtDoesNotExplode() {
        // 直径数百格的巨型石洞：首跳全中、MFP 极大，但 RT 必须软饱和
        // 旧参会把 RT 顶到 12–20s → 听感像直升机盘旋
        List<HitPoint> hits = new ArrayList<>();
        AcousticMaterial stone = reflectionMaterial(0.05f, 0.25f, 0.8f);
        int rays = 120;
        int firstHits = 230;
        int firstMisses = 10;
        double firstDistSum = 0;
        for (int i = 0; i < firstHits; i++) {
            float d = 48f + (i % 11); // ~50 格自由程
            firstDistSum += d;
            Direction face0 = (i % 2 == 0) ? Direction.NORTH : Direction.EAST;
            Direction face1 = (i % 2 == 0) ? Direction.SOUTH : Direction.WEST;
            hits.add(new HitPoint(0, i, 64, i, d, d, stone, face0));
            hits.add(new HitPoint(1, i + 2, 64, i + 2, d + 52f, 52f, stone, face1));
            hits.add(new HitPoint(2, i + 4, 64, i + 4, d + 100f, 48f, stone, face0));
        }
        float[] dens = new float[]{0.35f};
        RoomEstimate room = RoomAccumulator.accumulate(
                hits, rays, 5, 64, false, 17f, 34f,
                firstMisses, firstHits, firstDistSum, dens);
        assertTrue(room.valid);
        assertTrue("mega mfp expected, got " + room.meanFreePath, room.meanFreePath > 40f);
        assertFalse(RoomSemantics.isOutdoorDry(room));
        // 仍要有洞感
        assertTrue("echo still present, got " + room.echoTime, room.echoTime >= 0.10f);
        assertTrue("wet still strong, got " + RoomSemantics.wetTarget(room, 0.85f),
                RoomSemantics.wetTarget(room, 0.85f) >= 0.40f);
        // 关键：能量衰减不再保守到 10s+ 恒定云
        assertTrue("mega RT must soft-cap, got " + room.rt60, room.rt60 <= 8.5f);
        assertTrue("mega RT should not be tiny, got " + room.rt60, room.rt60 >= 1.2f);
    }

    @Test
    public void midSizeCaveStillHasAudibleReverb() {
        // 回归：中等山洞（mfp~20）不应被巨型洞修正误伤
        List<HitPoint> hits = new ArrayList<>();
        AcousticMaterial stone = reflectionMaterial(0.05f, 0.25f, 0.8f);
        int rays = 100;
        int firstHits = 180;
        int firstMisses = 20;
        double firstDistSum = 0;
        for (int i = 0; i < firstHits; i++) {
            float d = 16f + (i % 5);
            firstDistSum += d;
            Direction face0 = (i % 2 == 0) ? Direction.NORTH : Direction.UP;
            Direction face1 = (i % 2 == 0) ? Direction.SOUTH : Direction.DOWN;
            hits.add(new HitPoint(0, i, 40, i, d, d, stone, face0));
            hits.add(new HitPoint(1, i + 1, 40, i + 1, d + 14f, 14f, stone, face1));
        }
        float[] dens = new float[]{0.3f};
        RoomEstimate room = RoomAccumulator.accumulate(
                hits, rays, 5, 64, false, 17f, 34f,
                firstMisses, firstHits, firstDistSum, dens);
        assertTrue(room.valid);
        assertFalse(RoomSemantics.isOutdoorDry(room));
        assertTrue("mid cave wet, got " + RoomSemantics.wetTarget(room, 0.85f),
                RoomSemantics.wetTarget(room, 0.85f) >= 0.40f);
        assertTrue("mid cave RT hall-like, got " + room.rt60, room.rt60 >= 1.0f);
        assertTrue("echo kept, depth=" + room.echoDepth, room.echoDepth >= 0.05f
                || room.echoTime >= 0.08f);
    }

    @Test
    public void highHitSmallModerateRtRoomDoesNotSaturateWetness() {
        float wet = RoomSemantics.wetTarget(room(1.10f, 2.8f, 0.62f, 0.033f), 0.85f);
        assertTrue("tiny wet=" + wet, wet >= 0.45f && wet <= 0.68f);
    }

    @Test
    public void wetnessRisesWithRtForTheSameGeometry() {
        float shortWet = RoomSemantics.wetTarget(room(0.65f, 4.6f, 0.25f, 0.054f), 0.85f);
        float longWet = RoomSemantics.wetTarget(room(4.0f, 4.6f, 0.25f, 0.054f), 0.85f);

        assertTrue(longWet > shortWet + 0.12f);
        assertTrue(longWet >= 0.70f);
    }

    @Test
    public void temporalFusionSuppressesSmallRoomSlap() {
        float depth = RoomSemantics.echoDepthTarget(room(2.2f, 2.8f, 0.62f, 0.033f));
        assertTrue("depth=" + depth, depth < 0.04f);
    }

    @Test
    public void hardSphereKeepsOnlyRestrainedDiscreteCue() {
        float depth = RoomSemantics.echoDepthTarget(room(4.0f, 4.6f, 0.25f, 0.054f));
        assertTrue("depth=" + depth, depth >= 0.05f && depth <= 0.16f);
    }

    @Test
    public void suppliedLargeCaveRestoresDistantWallScaleWithoutRaisingSlap() {
        RoomEstimate cave = room(3.22f, 26.3f, 0.35f, 0.178f);
        cave.hitDensity = 0.39f;
        cave.openSpace = 0.26f;
        cave.echoDepth = 0.61f;

        float slap = RoomSemantics.echoDepthTarget(cave);
        float scale = RoomSemantics.distantWallDepthTarget(cave);

        assertTrue("slap must remain restrained=" + slap, slap <= 0.1401f);
        assertTrue("distant scale depth=" + scale, scale >= 0.22f && scale <= 0.34f);
    }

    @Test
    public void distantWallScaleIsSuppressedInSmallRoomsAndPlains() {
        RoomEstimate small = room(0.65f, 3.0f, 0.45f, 0.033f);

        assertTrue("small-room scale=" + RoomSemantics.distantWallDepthTarget(small),
                RoomSemantics.distantWallDepthTarget(small) < 0.02f);
        assertEquals(0f, RoomSemantics.distantWallDepthTarget(RoomEstimate.outdoorish()), 0.0001f);
    }

    @Test
    public void sandstoneShortensRtForIdenticalGeometry() {
        RoomEstimate sandstone = enclosedFixture(reflectionMaterial(0.22f, 0.62f, 0.42f));
        RoomEstimate stone = enclosedFixture(reflectionMaterial(0.05f, 0.25f, 0.80f));

        assertTrue("sandstone=" + sandstone.rt60 + " stone=" + stone.rt60,
                sandstone.rt60 < stone.rt60);
        assertTrue(sandstone.diffusion > stone.diffusion);
        assertTrue(sandstone.hfGain < stone.hfGain);
    }

    @Test
    public void smallSandstoneRoomEchoFusesBelowSeventyFiveMilliseconds() {
        RoomEstimate small = enclosedFixture(reflectionMaterial(0.22f, 0.62f, 0.42f));

        assertTrue("echo=" + small.echoTime,
                small.echoTime >= 0.020f && small.echoTime <= 0.050f);
    }

    @Test
    public void longRtMakesEarlyReflectionRelativelySubordinate() {
        RoomEstimate shortRt = room(0.65f, 4.6f, 0.25f, 0.054f);
        RoomEstimate longRt = room(4.0f, 4.6f, 0.25f, 0.054f);

        assertTrue(RoomSemantics.earlyReflectionTarget(longRt)
                < RoomSemantics.earlyReflectionTarget(shortRt));
    }

    @Test
    public void identicalRoomGeometryPreservesMaterialOrdering() {
        RoomEstimate diamond = enclosedFixture(MaterialTable.ofNames("diamond_block", "metal"));
        RoomEstimate stone = enclosedFixture(MaterialTable.ofNames("stone", "stone"));
        RoomEstimate wood = enclosedFixture(MaterialTable.ofNames("oak_planks", "wood"));
        RoomEstimate wool = enclosedFixture(MaterialTable.ofNames("white_wool", "wool"));

        assertTrue("diamond=" + diamond.rt60 + " stone=" + stone.rt60,
                diamond.rt60 > stone.rt60);
        assertTrue("stone=" + stone.rt60 + " wood=" + wood.rt60,
                stone.rt60 > wood.rt60);
        assertTrue("wood=" + wood.rt60 + " wool=" + wool.rt60,
                wood.rt60 > wool.rt60);
        assertTrue(diamond.hfGain > stone.hfGain);
        assertTrue(stone.hfGain > wood.hfGain);
        assertTrue(wood.hfGain > wool.hfGain);
        assertTrue(wool.diffusion > wood.diffusion);
        assertTrue(RoomSemantics.echoDepthTarget(diamond)
                > RoomSemantics.echoDepthTarget(wool));
    }

    @Test
    public void summaryDistinguishesRawAndEffectiveReflectionDepth() {
        RoomEstimate r = room(4f, 4.6f, 0.25f, 0.054f);

        String summary = RoomSemantics.summarize(
                r, 0.84f, 0.10f, false, "fdn-javasound");

        assertTrue(summary, summary.contains("echo=54ms/0.40->0.10"));
        assertTrue(summary, summary.contains("scale="));
        assertTrue(summary, summary.contains("rt=4.00s"));
    }

    @Test
    public void wallSummaryShowsFirstOccludedTransmissionBand() {
        ParameterBank bank = new ParameterBank();
        ParameterBank.RadiatorParams clear = new ParameterBank.RadiatorParams();
        ParameterBank.RadiatorParams wall = new ParameterBank.RadiatorParams();
        wall.occluded = true;
        wall.wallThickness = 1.05f;
        wall.wallFamily = AcousticMaterial.Family.WOOD;
        wall.wallLowGain = 0.41f;
        wall.wallMidGain = 0.23f;
        wall.occlusionCutoffHz = 2_650f;
        bank.publish(room(1.8f, 8f, 0.5f, 0.06f),
                new ParameterBank.RadiatorParams[]{clear, wall});

        String summary = SoundfieldPipeline.firstOccludedSummary(bank.read());

        assertTrue(summary, summary.contains("occ=1.05/wood/0.41/0.23/2650Hz"));
    }

    private static RoomEstimate room(float rt, float mfp, float diffusion, float echoTime) {
        RoomEstimate r = new RoomEstimate();
        r.valid = true;
        r.hitDensity = 0.97f;
        r.openSpace = 0.02f;
        r.rt60 = rt;
        r.meanFreePath = mfp;
        r.diffusion = diffusion;
        r.hfGain = 0.55f;
        r.earlyRefGain = 0.59f;
        r.lateRefGain = 0.89f;
        r.echoTime = echoTime;
        r.echoDepth = 0.40f;
        return r;
    }

    private static RoomEstimate enclosedFixture(AcousticMaterial material) {
        List<HitPoint> hits = new ArrayList<>();
        int firstHits = 190;
        double firstDistance = 0;
        for (int i = 0; i < firstHits; i++) {
            float d = 3f + (i % 3) * 0.2f;
            firstDistance += d;
            hits.add(new HitPoint(0, i, 40, i, d, d, material, Direction.NORTH));
            hits.add(new HitPoint(1, i + 1, 40, i + 1, d + 3f, 3f, material, Direction.SOUTH));
        }
        return RoomAccumulator.accumulate(hits, 100, 5, 64, false,
                17f, 34f, 10, firstHits, firstDistance, new float[]{0.3f});
    }

    private static AcousticMaterial reflectionMaterial(
            float absorption, float roughness, float hfReflect) {
        return new AcousticMaterial(
                AcousticMaterial.Family.NEUTRAL,
                absorption,
                roughness,
                hfReflect,
                0.6f,
                0.5f,
                0.9f,
                0.7f);
    }
}
