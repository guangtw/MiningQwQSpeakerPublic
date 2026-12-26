package com.example.audio.soundfield;

import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.AcousticMaterial;
import com.example.audio.soundfield.propagation.HitPoint;
import com.example.audio.soundfield.propagation.RoomAccumulator;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import com.example.audio.soundfield.propagation.WallReturnSolver;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Random;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import static org.junit.Assert.*;

/** Optional listening export: MQ_AUDIO_CAPTURE names an output directory. Signed LE stereo PCM, 48 kHz. */
public class ConcertListeningFixtureTest {
    private static final int RATE = 48000, FRAMES = 512;

    @Test public void renderMovingListener() throws Exception {
        String destination = System.getenv("MQ_AUDIO_CAPTURE");
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() { return Path.of("build", "test-game").toAbsolutePath(); }
        });
        Path dir = Files.createDirectories(destination == null ? Path.of("build", "listening-test") : Path.of(destination));
        int blocks = 900;
        byte[][] score = new byte[blocks][FRAMES * 4];
        Random noise = new Random(783);
        double[] pitches = {220, 329.63, 392, 261.63, 293.66, 349.23, 440, 329.63};
        for (int b = 0; b < blocks; b++) {
            for (int i = 0; i < FRAMES; i++) {
                double t = (b * FRAMES + i) / (double) RATE;
                double beat = t % 0.30;
                double w = 2 * Math.PI * pitches[(int)(t / 0.30) % pitches.length] * beat;
                double note = Math.sin(w) + 0.42 * Math.sin(2*w) + 0.24 * Math.sin(4*w) + 0.15 * Math.sin(9*w);
                double strike = Math.exp(-beat*55) * (noise.nextDouble()-0.5);
                double kick = Math.sin(2*Math.PI*62*t) * Math.exp(-(t % 0.60)*18);
                int sample = (int)(5000 * (note*Math.exp(-beat*9) + strike + 0.6*kick));
                if (t > 8.3) sample = 0;
                int n = i * 4;
                score[b][n] = score[b][n+2] = (byte) sample;
                score[b][n+1] = score[b][n+3] = (byte)(sample >> 8);
            }
        }
        for (int count : new int[]{1, 8, 32}) {
            ParameterBank bank = new ParameterBank();
            // A close wall on the player's right, a more distant wall on the left.
            List<HitPoint> hits = new ArrayList<>();
            for (int ray = 0; ray < 64; ray++) {
                boolean right = ray < 42;
                float distance = (right ? 3 : 10) + (ray % 5) * 0.3f;
                hits.add(new HitPoint(0, right ? -distance : distance, 65, 0, distance, distance,
                        AcousticMaterial.NEUTRAL, right ? Direction.EAST : Direction.WEST));
            }
            RoomEstimate room = RoomAccumulator.accumulate(hits, 32, 5, 64, false, 17, 34,
                    0, 64, 400, new float[]{0.5f});
            room.rt60 = 2.2f; room.hitDensity = 0.75f; room.openSpace = 0.10f;
            room.earlyRefGain = 0.9f; room.earlyRefDelaySec = 0.036f;
            room.meanFreePath = 14; room.echoTime = 0.11f; room.echoDepth = 0.4f;
            ParameterBank.RadiatorParams[] voices = new ParameterBank.RadiatorParams[count];
            for (int v = 0; v < count; v++) {
                ParameterBank.RadiatorParams p = new ParameterBank.RadiatorParams();
                p.pos = new BlockPos(v, 64, 8); p.active = true;
                p.worldX = v % 5; p.worldY = 65; p.worldZ = 8 + v / 5;
                p.volume01 = 0.40f; p.range = 64; p.reverbSend = 0.5f;
                // Exercise all six read heads in the callback timing fixture.
                var paths = new ArrayList<WallReturnSolver.Return>(6);
                Vec3d ear = new Vec3d(0,64,0);
                Vec3d source = new Vec3d(p.worldX,p.worldY,p.worldZ);
                for (Direction normal : Direction.values()) {
                    Vec3d axis = new Vec3d(normal.getOffsetX(),normal.getOffsetY(),normal.getOffsetZ());
                    var plane = new WallReturnSolver.Plane(ear.subtract(axis.multiply(24)),normal);
                    Vec3d hit = WallReturnSolver.specularPoint(plane,ear,source);
                    double excess = ear.distanceTo(hit)+source.distanceTo(hit)-source.distanceTo(ear);
                    paths.add(new WallReturnSolver.Return(normal.ordinal(),hit.x,hit.y,hit.z,
                            (float)(excess/340),0.10f,0.70f));
                }
                p.wallReturns = List.copyOf(paths);
                voices[v] = p;
            }
            bank.publish(room, voices);
            SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(false), bank);
            renderer.open(RATE, 2, false, true);
            ListenerState listener = new ListenerState();
            byte[] output = new byte[score.length * FRAMES * 4];
            var channels = new ChannelFingerprint();
            listener.set(0, 65, 0, 0, 0);
            for (int b = 0; b < 220; b++) renderer.process(score[b], FRAMES, listener);
            long[] times = new long[blocks];
            for (int b = 0; b < blocks; b++) {
                listener.set(0, 65, 0, 360f * b / (blocks-1), 0);
                long begin = System.nanoTime();
                renderer.process(score[b], FRAMES, listener);
                times[b] = System.nanoTime() - begin;
                channels.add(renderer);
                if (count != 1) continue;
                for (int i = 0; i < FRAMES; i++) {
                    int n = (b * FRAMES + i)*4;
                    put(output, n, renderer.dryL()[i]);
                    put(output, n+2, renderer.dryR()[i]);
                }
            }
            renderer.close();
            String reference = switch (count) {
                case 1 -> "335b3130a413f5df1b251a3f9843ad741f54b5c7a3c2c4b55bca7bdcc3efd72e";
                case 8 -> "62d7b6d35b5bf494c2cbe2d500c3f1711acb00f9ba583c9c5452423a23a49cac";
                case 32 -> "19affe20800824ca83801d299d37ed0e0928a22cb4fb0815bfb1db58880712e9";
                default -> throw new AssertionError("Missing acoustic reference for " + count + " radiators");
            };
            assertEquals("Stereo and reverb response for " + count + " radiators", reference, channels.finish());
            Arrays.sort(times);
            Files.writeString(dir.resolve("voices-"+count+".txt"), times[blocks/2]+" "+times[blocks*95/100]);
            if (count == 1) {
                String digest = java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(output));
                assertEquals("1.21.4 acoustic reference captured from the pre-migration private edition",
                        "966726af26b365afed40431c2e02df406565b68e281dd7aff036ce3832c34498", digest);
                Files.write(dir.resolve("concert.pcm"), output);
            }
            if (count == 32) {
                var stageA = new java.util.HashSet<BlockPos>();
                var stageB = new java.util.HashSet<BlockPos>();
                for (int i = 0; i < count; i++) (i % 2 == 0 ? stageA : stageB).add(voices[i].pos);
                renderer.open(RATE, 2, false, true);
                var pairChannels = new ChannelFingerprint();
                for (int b = -220; b < blocks; b++) {
                    int index = Math.max(0, b);
                    var a = new SoundfieldRenderer.PcmBus(score[index], stageA, 1);
                    var bBus = new SoundfieldRenderer.PcmBus(score[(index + 45) % blocks], stageB, 2);
                    listener.set(0, 65, 0, 360f * index / (blocks - 1), 0);
                    var pair = List.of(a, bBus);
                    long begin = System.nanoTime();
                    renderer.processBuses(pair, FRAMES, listener);
                    if (b >= 0) {
                        times[b] = System.nanoTime() - begin;
                        pairChannels.add(renderer);
                    }
                }
                Arrays.sort(times);
                Files.writeString(
                        dir.resolve("two-fields-32.txt"), times[blocks / 2] + " " + times[blocks * 95 / 100]);
                assertEquals("Moving listener between two independent fields of 16 radiators",
                        "1fdcbae3377a7f7aa0858bf8a3e825ec5a24a8271788e8801db00f675b9ecbcb", pairChannels.finish());
                renderer.close();
            }
        }
    }

    /** Interleaved signed 16-bit left, right and reverb send, in playback order. */
    private static final class ChannelFingerprint {
        private final java.security.MessageDigest digest;
        private final byte[] block = new byte[FRAMES * 6];

        ChannelFingerprint() throws java.security.NoSuchAlgorithmException {
            digest = java.security.MessageDigest.getInstance("SHA-256");
        }

        void add(SoundfieldRenderer renderer) {
            for (int i = 0; i < FRAMES; i++) {
                put(block, i * 6, renderer.dryL()[i]);
                put(block, i * 6 + 2, renderer.dryR()[i]);
                put(block, i * 6 + 4, renderer.wetSend()[i]);
            }
            digest.update(block);
        }

        String finish() {
            return java.util.HexFormat.of().formatHex(digest.digest());
        }
    }

    private static void put(byte[] data, int i, float x) {
        assertTrue(Float.isFinite(x));
        int sample = Math.round(Math.max(-1f, Math.min(1f, x)) * 32767);
        data[i] = (byte)sample;
        data[i+1] = (byte)(sample >> 8);
    }
}
