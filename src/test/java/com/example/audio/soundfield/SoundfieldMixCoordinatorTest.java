package com.example.audio.soundfield;

import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SoundfieldMixCoordinatorTest {
    private static final BlockPos A = new BlockPos(1, 2, 3);
    private static final BlockPos B = new BlockPos(20, 2, 3);

    @Test public void selectingFallbackAfterQueuedFilmVoiceAndMusicIsSampleExact() {
        for (int rate : new int[]{44100,48000}) {
            int preferred=rate==44100 ? 48000 : 44100;
            var pending=new SoundfieldMixCoordinator(preferred,preferred/4);
            var reference=new SoundfieldMixCoordinator(rate,rate/4);
            for (var mix : new SoundfieldMixCoordinator[]{pending,reference}) {
                var music=mix.open(A,44100);
                var film=mix.openScreening(A);
                var voice=mix.openMicrophone(A);
                var other=mix.open(B,32000);
                byte[] tone=new byte[4096*4];
                for (int i=0;i<4096;i++) write(tone,i,(short)(9100*Math.sin(.06*i)));
                mix.submit(music,tone,4096,Set.of(A));
                mix.submit(film,tone,4096,Set.of(A));
                mix.submit(voice,constant(4096,(short)1300),4096,Set.of(A));
                mix.submit(other,tone,4096,Set.of(B));
            }
            assertTrue(pending.prepareOutput(value->rate));
            for (int n=0;n<8;n++) {
                var actual=pending.render(512);
                var expected=reference.render(512);
                assertEquals(2,actual.size());
                for (int i=0;i<2;i++) assertArrayEquals(expected.get(i).pcm,actual.get(i).pcm);
            }
            assertThrows(IllegalStateException.class,()->pending.prepareOutput(value->preferred));
        }
    }

    @Test(timeout=6000) public void disconnectAndInputNeverWaitForTheDeviceProbe() throws Exception {
        var mix=new SoundfieldMixCoordinator(48000,12000);
        var film=mix.openScreening(A);
        var started=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        var selection=new FutureTask<>(()->mix.prepareOutput(rate->{
            assertFalse(Thread.holdsLock(mix));
            started.countDown();
            try { assertTrue(finish.await(3,TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return 44100;
        }));
        Thread.ofPlatform().daemon().start(selection);
        try {
            assertTrue(started.await(2,TimeUnit.SECONDS));
            mix.submit(film,constant(960,(short)5400),960,Set.of(A));
            assertEquals(20,mix.pendingMs(film));
            mix.close(film);
            assertEquals(-1,mix.pendingMs(film));
        } finally { finish.countDown(); }
        assertFalse(selection.get(2,TimeUnit.SECONDS));
        assertEquals(48000,mix.outputRate(),0);
    }

    @Test public void replacingDeviceKeepsSourceTimeAndFadesInWithoutReplayingOldAudio() {
        var mix=new SoundfieldMixCoordinator(48000,12000);
        var film=mix.openScreening(A);
        mix.submit(film,constant(2400,(short)8000),2400,Set.of(A));
        mix.submit(film,constant(4800,(short)-6400),4800,Set.of(A));
        assertEquals(8000,sample(mix.render(2400).getFirst().pcm,2300),1);
        assertEquals(100,mix.pendingMs(film));
        assertTrue(mix.restoreOutput(previous->44100));
        assertEquals(100,mix.pendingMs(film));
        var resumed=mix.render(2205).getFirst().pcm;
        assertEquals(0,sample(resumed,0));
        assertEquals(-6400,sample(resumed,512),1);
        assertEquals(50,mix.pendingMs(film));
        assertTrue(mix.restoreOutput(previous->previous));
        resumed=mix.render(512).getFirst().pcm;
        assertEquals(0,sample(resumed,0));
        assertEquals(-6400,sample(resumed,500),1);
        assertEquals(38,mix.pendingMs(film));
    }

    @Test public void filmPreservesStereoAndLeavesTheMusicCursorAndOtherDeskAlive() {
        var mix = new SoundfieldMixCoordinator(48000, 16384);
        var music = mix.open(A, 48000);
        var film = mix.openScreening(A);
        var other = mix.open(B, 48000);
        var stereo = constant(4096, (short)9600);
        for (int i=0; i<4096; i++) {
            stereo[i*4+2] = (byte)-5500;
            stereo[i*4+3] = (byte)(-5500 >> 8);
        }
        mix.submit(music,constant(4096,(short)2200),4096,Set.of(A));
        mix.submit(music,constant(4096,(short)6200),4096,Set.of(A));
        mix.submit(other,constant(8192,(short)4100),8192,Set.of(B));
        mix.submit(film,stereo,4096,Set.of(A));
        var output = mix.render(4096);
        assertEquals(2,output.size());
        byte[] a = output.stream().filter(p -> p.owner.equals(A)).findFirst().orElseThrow().pcm;
        assertEquals(9600,sample(a,3999),2);
        assertEquals(-5500,(short)((a[15999]<<8)|(a[15998]&255)),2);
        assertEquals(4100,sample(output.stream().filter(p -> p.owner.equals(B)).findFirst().orElseThrow().pcm,3999),2);
        mix.close(film);
        assertEquals(6200,sample(mix.render(4096).stream().filter(p -> p.owner.equals(A))
                .findFirst().orElseThrow().pcm,3999),2);
    }

    @Test public void twoMicrophonesDuckOnlyTheirOwnBackingAndReleaseIt() {
        var mix=new SoundfieldMixCoordinator(48000,8192);
        var lead=mix.openMicrophone(A);
        var backing=mix.open(A,48000);
        var harmony=mix.openMicrophone(A);
        var other=mix.open(B,48000);
        var song=constant(4096,(short)12000);
        mix.submit(backing,song,4096,Set.of(A));
        mix.submit(other,song,4096,Set.of(B));
        mix.submit(lead,constant(4096,(short)3000),4096,Set.of(A));
        mix.submit(harmony,constant(4096,(short)2000),4096,Set.of(A));
        var buses=mix.render(4096);
        assertEquals(2,buses.size());
        assertEquals(9700,sample(buses.stream().filter(b->b.owner.equals(A)).findFirst().orElseThrow().pcm,4095),90);
        assertEquals(12000,sample(buses.stream().filter(b->b.owner.equals(B)).findFirst().orElseThrow().pcm,4095),2);
        mix.close(lead);
        mix.close(harmony);
        mix.close(other);
        assertEquals(1,mix.activeCount());
        for(int i=0;i<30;i++) {
            mix.submit(backing,song,4096,Set.of(A));
            buses=mix.render(4096);
        }
        assertEquals(12000,sample(buses.getFirst().pcm,4095),15);
    }

    @Test public void duckingProfilesSwitchDuringSpeechWithoutMutingTheVoiceOrJumping() {
        assertSame(MicDucking.SPEECH, MicDucking.fromId(0));
        assertSame(MicDucking.SPEECH, MicDucking.fromId(999));
        var mix=new SoundfieldMixCoordinator(48000,8192);
        var backing=mix.open(A,48000);
        var mic=mix.openMicrophone(A);
        var song=constant(4096,(short)10000);
        var talk=constant(4096,(short)3000);
        int previous=-1;
        for (var mode: new MicDucking[]{MicDucking.OFF,MicDucking.SPEECH,MicDucking.SINGING,MicDucking.OFF}) {
            mic.setDucking(mode);
            for(int chunk=0;chunk<26;chunk++) {
                mix.submit(backing,song,4096,Set.of(A));
                mix.submit(mic,talk,4096,Set.of(A));
                byte[] pcm=mix.render(4096).getFirst().pcm;
                if(previous!=-1) assertEquals(previous,sample(pcm,0),12);
                previous=sample(pcm,4095);
            }
            int target=switch(mode) { case SPEECH->6900; case SINGING->10100; case OFF->13000; };
            assertEquals(target,previous,9);
        }
    }

    @Test public void replacingOrPausingMusicNeverStopsTheMic() {
        var mix=new SoundfieldMixCoordinator(48000,2048);
        var music=mix.open(A,48000);
        var live=mix.openMicrophone(A);
        mix.pause(music);
        mix.submit(live,constant(1024,(short)5000),1024,Set.of(A));
        assertEquals(5000,sample(mix.render(1024).getFirst().pcm,1000),2);
        var next=mix.open(A,44100);
        mix.close(music);
        assertEquals(2,mix.activeCount());
        mix.close(next);
        mix.close(live);
        assertEquals(0,mix.activeCount());
    }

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
