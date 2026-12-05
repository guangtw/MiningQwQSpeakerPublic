package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.BinauralMapper;
import com.example.audio.soundfield.dsp.DirectionalEarlyReflections;
import com.example.audio.soundfield.propagation.*;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class DirectionalAcousticsTest {
    @Test public void rearAndOverheadHaveCoincidentEars() {
        float[] out = new float[3];
        for (float az : new float[]{-3.14159f, 3.14159f}) {
            BinauralMapper.map(az, 0, 48000, out);
            assertEquals(0, out[2], 0.01);
        }
        BinauralMapper.map(1.57f, 1.57079f, 48000, out);
        assertEquals(0, out[2], 0.01);
        assertEquals(out[0], out[1], 0.001);
    }

    @Test public void positiveElevationMeansAbovePlayerEvenWhenLookingDown() {
        assertTrue(DirectPathSolver.worldToHeadAzEl(0, 2, 1, 0, 25)[1] > 0);
    }

    @Test public void onlyContiguousIdenticallyDrivenCabinetsShareAVoice() {
        List<RadiatorState> cabinets = new ArrayList<>();
        for (int y : new int[]{4, 1, 8, 3, 5, 0}) {
            RadiatorState r = new RadiatorState(new BlockPos(0,y,0));
            r.role = RadiatorRole.LINE_ARRAY;
            r.owner = y == 5 ? new BlockPos(1,0,0) : BlockPos.ORIGIN;
            r.arrayLayer = y == 0 ? 6 : 0;
            if (y == 4) r.delayMs = 50;
            cabinets.add(r);
        }
        var groups = SoundfieldEngine.mergeLineArrayColumns(cabinets);
        assertEquals(5, groups.size());
        assertEquals(2, groups.getFirst().stackCount);
        assertEquals(1.0, groups.getFirst().y, 0.0);
        assertEquals(30f, groups.getFirst().bottomTilt, 0f);
        assertEquals(0f, groups.getFirst().topTilt, 0f);
        float below = (float) -Math.sin(Math.toRadians(30));
        assertEquals(1f, com.example.audio.soundfield.dsp.RadiationPattern.arrayHighBand(below,0,30), 0f);
        assertTrue(com.example.audio.soundfield.dsp.RadiationPattern.arrayHighBand(below,0,0) < 0.8f);
    }

    @Test public void samplingKeepsBounceChainsAndCoversBothPasses() {
        List<HitPoint> hits = new ArrayList<>();
        for (int ray = 0; ray < 600; ray++) {
            for (int bounce = 0; bounce < 3; bounce++) {
                hits.add(new HitPoint(bounce, ray, 0, 0, 4+bounce, 3, AcousticMaterial.NEUTRAL, Direction.NORTH));
            }
        }
        var selected = DirectPathSolver.sourcePaths(hits, 64);
        assertEquals(192, selected.size());
        assertTrue(selected.get(0).x < 10 && selected.get(191).x > 590);
        for (int i = 0; i < selected.size(); i++) {
            assertEquals(i % 3, selected.get(i).round);
            assertEquals(selected.get(i-i%3).x, selected.get(i).x, 0);
        }
    }

    @Test public void wallReturnFollowsMeasuredDelayAndMirrorsWhenListenerTurns() {
        HitPoint hit = new HitPoint(0, -3.4, 2, 0, 3.4f, 3.4f, AcousticMaterial.NEUTRAL, Direction.EAST);
        RoomEstimate room = RoomAccumulator.accumulate(List.of(hit,hit), 1, 5, 64, false, 17,34,
                0,2,6.8,new float[]{0.5f});
        for (int yaw : new int[]{0,180}) {
            var field = new DirectionalEarlyReflections();
            field.configure(48000);
            float[] out = new float[2];
            int first = -1;
            for (int b=0; b<20; b++) {
                field.prepare(room, yaw, 48000, 128);
                for (int i=0; i<128; i++) {
                    int frame = b*128+i;
                    field.process(frame == 0 ? 1f : 0f, out);
                    if (out[0]+out[1] > 0.001f) {
                        if (first < 0) first = frame;
                        assertTrue(yaw == 0 ? out[1] > out[0]*2 : out[0] > out[1]*2);
                    }
                }
            }
            assertEquals(960, first);
        }
    }

    @Test public void renderedHeadShadowDependsOnFrequencyAndUsesBlockedArrival() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() { return Path.of("build", "test-game").toAbsolutePath(); }
        });
        double bass = earDifferenceDb(120, false);
        double treble = earDifferenceDb(6500, false);
        double reflected = earDifferenceDb(6500, true);
        System.out.printf(java.util.Locale.ROOT, "Interaural R/L dB: 120Hz %.2f, 6500Hz %.2f, reflected %.2f%n",
                bass, treble, reflected);
        assertTrue(Math.abs(bass) < 1.0);
        assertTrue(treble > 5.0);
        assertTrue(reflected < -5.0);
    }

    private static double earDifferenceDb(float hz, boolean blocked) {
        var bank = new ParameterBank();
        var p = new ParameterBank.RadiatorParams();
        p.active = true; p.pos = new BlockPos(-4,0,0);
        p.worldX = -4; p.range = 64; p.volume01 = 0.12f;
        p.occluded = blocked;
        p.arrivalOffsetX = blocked ? 8 : 0;
        bank.publish(RoomEstimate.outdoorish(), new ParameterBank.RadiatorParams[]{p});
        var renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        var ear = new ListenerState();
        ear.set(0,0,0,0,0);
        renderer.open(48000,2,false,true);
        double l = 0, r = 0;
        byte[] input = new byte[512*4];
        for (int b=0; b<96; b++) {
            for (int i=0; i<512; i++) {
                short s = (short)(5000*Math.sin(2*Math.PI*hz*(b*512+i)/48000));
                input[i*4] = input[i*4+2] = (byte)s;
                input[i*4+1] = input[i*4+3] = (byte)(s >> 8);
            }
            renderer.process(input,512,ear);
            if (b<85) continue;
            for (int i=0; i<512; i++) {
                l += renderer.dryL()[i] * renderer.dryL()[i];
                r += renderer.dryR()[i] * renderer.dryR()[i];
            }
        }
        renderer.close();
        return 10*Math.log10(r/l);
    }
}
