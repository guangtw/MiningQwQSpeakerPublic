package com.example.audio.soundfield;

import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SoundfieldDualConcertMixTest {
    private static final BlockPos A = new BlockPos(0, 64, 0);
    private static final BlockPos B = new BlockPos(80, 64, 0);

    @Test
    public void otherConcertSubwooferDoesNotHighpassThisConcert() {
        float alone = renderTone(80, RadiatorRole.SUBWOOFER, false, false);
        float withOtherSub = renderTone(80, RadiatorRole.SUBWOOFER, true, true);
        assertTrue("full range should be audible", alone > 0.0001f);
        assertEquals(alone, withOtherSub, alone * 0.01f);
    }

    @Test
    public void pausedConcertCabinetDoesNotChangeActiveConcertCrossover() {
        float alone = renderTone(80, RadiatorRole.SUBWOOFER, false, false);
        float withPausedSub = renderTone(80, RadiatorRole.SUBWOOFER, true, false);
        assertEquals(alone, withPausedSub, alone * 0.01f);
    }

    @Test
    public void otherConcertTweeterDoesNotShelfThisConcert() {
        float alone = renderTone(9000, RadiatorRole.TWEETER, false, false);
        float withOtherTweeter = renderTone(9000, RadiatorRole.TWEETER, true, true);
        assertTrue(alone > 0.0001f);
        assertEquals(alone, withOtherTweeter, alone * 0.01f);
    }

    @Test
    public void independentConcertsSuperposeAcrossTheStereoOverlapAndRelease() {
        float[] leftStage = passage(true, false);
        float[] rightStage = passage(false, true);
        float[] both = passage(true, true);
        double error = 0, reference = 0;
        for (int i = 0; i < both.length; i++) {
            double expected = leftStage[i] + rightStage[i];
            error += Math.pow(both[i] - expected, 2);
            reference += expected * expected;
        }
        double residual = Math.sqrt(error / reference);
        System.out.printf("Dual concert relative RMS residual %.8f%n", residual);
        assertTrue("relative RMS difference from isolated sum=" + residual, residual < 0.002);
    }

    @Test
    public void cappedStageKeepsItsStereoImageWhenAnOppositeStageJoins() {
        var cabinets = new java.util.ArrayList<SoundfieldEngine.MergedRadiator>();
        for (int i = 0; i < 6; i++) {
            var m = new SoundfieldEngine.MergedRadiator();
            m.owner = i < 4 ? A : B;
            m.x = i < 4 ? i - 2 : 16 + 2 * i;
            m.pos = new BlockPos((int) m.x, 64, 4);
            m.z = 4;
            m.y = 64;
            m.role = RadiatorRole.SURROUND;
            m.range = 64;
            m.volume01 = 0.8f;
            m.facing = i < 4 ? net.minecraft.util.math.Direction.NORTH : net.minecraft.util.math.Direction.SOUTH;
            cabinets.add(m);
        }
        SoundfieldEngine.assignStereoFeeds(cabinets.subList(0, 4));
        float before = cabinets.getFirst().stereoFeed;
        SoundfieldEngine.assignStereoFeeds(cabinets);
        assertEquals(before, cabinets.getFirst().stereoFeed, 0);
        assertEquals(-1f, cabinets.get(4).stereoFeed, 0);
        assertEquals(1f, cabinets.get(5).stereoFeed, 0);
        var ear = new ListenerState();
        ear.set(0, 64, 0, 0, 0);
        var kept = SoundfieldEngine.selectAudible(cabinets, ear, 2);
        assertEquals(2, kept.size());
        assertTrue(kept.stream().anyMatch(m -> A.equals(m.owner)));
        assertTrue(kept.stream().anyMatch(m -> B.equals(m.owner)));
    }

    @Test
    public void staleSpeakerMembershipCannotPlayAnotherOwnersProgramme() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        var bank = new ParameterBank();
        var cabinet = radiator(A, RadiatorRole.SURROUND);
        cabinet.owner = B;
        bank.publish(RoomEstimate.outdoorish(), new ParameterBank.RadiatorParams[] {cabinet});
        var renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48000, 2);
        byte[] oldTrack = new byte[512 * 4];
        for (int i = 0; i < 512; i++) putTone(oldTrack, i, 0.1 * Math.sin(i * 0.13));
        var stale = new SoundfieldRenderer.PcmBus(oldTrack, Set.of(A), 1, A);
        for (int block = 0; block < 60; block++) {
            renderer.processBuses(List.of(stale), 512, null);
            for (int i = 0; i < 512; i++)
                assertEquals(0f, Math.abs(renderer.dryL()[i]) + Math.abs(renderer.dryR()[i]), 0f);
        }
        renderer.close();
    }

    @Test
    public void lateralFirstArrivalsFavorOppositeEarsAndSwapOnTurning() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() { return Path.of("build","test-game").toAbsolutePath(); }
        });
        for (int yaw : new int[]{0,180}) {
            for (int side : new int[]{-1,1}) {
                var bank=new ParameterBank();
                var p=radiator(A,RadiatorRole.SURROUND);
                p.worldX=side*5; p.worldZ=2; p.worldY=64;
                bank.publish(RoomEstimate.outdoorish(),new ParameterBank.RadiatorParams[]{p});
                var renderer=new SoundfieldRenderer(SoundfieldConfig.defaults(),bank);
                renderer.open(48000,2);
                byte[] pcm=new byte[512*4];
                var ear=new ListenerState(); ear.set(0,64,0,yaw,0);
                for (int n=0;n<90;n++) renderer.process(pcm,512,ear);
                for (int n=0;n<190;n++) putTone(pcm,n,0.1*Math.sin(2*Math.PI*n*3200/48000));
                renderer.process(pcm,512,ear);
                double l=0, r=0;
                for (int n=0;n<512;n++) {
                    l+=Math.pow(renderer.dryL()[n],2); r+=Math.pow(renderer.dryR()[n],2);
                }
                double ratio=10*Math.log10(r/l);
                assertTrue("first-arrival dB="+ratio+" x="+side+" yaw="+yaw,
                        ratio*side*(yaw==0 ? -1 : 1)>0.5);
                renderer.close();
            }
        }
    }

    private static float[] passage(boolean playA, boolean playB) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        var bank = new ParameterBank();
        var a = radiator(A, RadiatorRole.SURROUND);
        var b = radiator(B, RadiatorRole.SURROUND);
        a.worldX = -5;
        b.worldX = 6;
        a.worldZ = b.worldZ = 4;
        a.worldY = b.worldY = 64;
        a.reverbSend = 0.75f;
        b.reverbSend = 0.65f;
        var room = RoomEstimate.outdoorish();
        room.valid = true;
        room.rt60 = 3.8f;
        room.hitDensity = 0.8f;
        room.openSpace = 0.1f;
        room.meanFreePath = 16;
        room.echoTime = 0.11f;
        room.echoDepth = 0.4f;
        bank.publish(room, new ParameterBank.RadiatorParams[] {a, b});
        var mix = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        mix.open(48000, 2, false, true);
        byte[] pulseA = new byte[2048], pulseB = new byte[2048];
        float[] result = new float[240 * 1024];
        var listener = new ListenerState();
        for (int block = 0; block < 240; block++) {
            listener.set(1.5 * Math.sin(block * 0.01), 64, 0, block * 0.3f, 0);
            for (int j = 0; j < 512; j++) {
                double t = (block * 512 + j) / 48000.0;
                putTone(pulseA, j, 0.07 * Math.sin(2 * Math.PI * 367 * t) * Math.exp(-12 * (t % 0.23)));
                putTone(pulseB, j, 0.08 * Math.sin(2 * Math.PI * 821 * t) * Math.exp(-15 * (t % 0.31)));
            }
            var buses = new java.util.ArrayList<SoundfieldRenderer.PcmBus>();
            if (playB && block >= 40 && block < 145)
                buses.add(new SoundfieldRenderer.PcmBus(pulseB, Set.of(B), 2));
            if (playA)
                buses.add(new SoundfieldRenderer.PcmBus(pulseA, Set.of(A), 1));
            if (buses.isEmpty())
                buses.add(new SoundfieldRenderer.PcmBus(pulseA, Set.of(), 9));
            mix.processBuses(buses, 512, listener);
            for (int j = 0; j < 512; j++) {
                result[block * 1024 + 2 * j] = mix.dryL()[j];
                result[block * 1024 + 2 * j + 1] = mix.dryR()[j];
            }
        }
        mix.close();
        return result;
    }

    private static void putTone(byte[] pcm, int frame, double value) {
        int sample = (int) (value * 32767);
        pcm[frame * 4] = pcm[frame * 4 + 2] = (byte) sample;
        pcm[frame * 4 + 1] = pcm[frame * 4 + 3] = (byte) (sample >> 8);
    }

    private static float renderTone(int frequency, RadiatorRole otherRole,
                                    boolean otherCabinet, boolean otherBus) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48_000f, 2, false, false);
        ParameterBank.RadiatorParams full = radiator(A, RadiatorRole.SURROUND);
        ParameterBank.RadiatorParams sub = radiator(B, otherRole);
        bank.publish(RoomEstimate.outdoorish(), otherCabinet
                ? new ParameterBank.RadiatorParams[] {full, sub}
                : new ParameterBank.RadiatorParams[] {full});
        byte[] tone = new byte[512 * 4];
        byte[] silence = new byte[tone.length];
        double energy = 0;
        for (int block = 0; block < 100; block++) {
            for (int i = 0; i < 512; i++) {
                short value = (short) Math.round(12_000 * Math.sin(
                        2 * Math.PI * frequency * (block * 512 + i) / 48_000.0));
                int off = i * 4;
                tone[off] = tone[off + 2] = (byte) value;
                tone[off + 1] = tone[off + 3] = (byte) (value >>> 8);
            }
            List<SoundfieldRenderer.PcmBus> buses = otherBus
                    ? List.of(new SoundfieldRenderer.PcmBus(tone, Set.of(A), 1),
                            new SoundfieldRenderer.PcmBus(silence, Set.of(B), 2))
                    : List.of(new SoundfieldRenderer.PcmBus(tone, Set.of(A), 1));
            renderer.processBuses(buses, 512, null);
            if (block == 99) {
                for (int i = 0; i < 512; i++) {
                    float sample = renderer.dryL()[i];
                    energy += sample * sample;
                }
            }
        }
        renderer.close();
        return (float) Math.sqrt(energy / 512);
    }

    private static ParameterBank.RadiatorParams radiator(BlockPos pos, RadiatorRole role) {
        ParameterBank.RadiatorParams p = new ParameterBank.RadiatorParams();
        p.pos = pos;
        p.active = true;
        p.volume01 = 0.1f;
        p.range = 64f;
        p.role = role;
        p.distance = 4f;
        p.wallGain = 1f;
        p.directHf = 1f;
        return p;
    }
}
