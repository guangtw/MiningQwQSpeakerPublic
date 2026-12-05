package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.FeedbackDelayNetwork;
import com.example.audio.soundfield.dsp.SpecularEchoes;
import com.example.audio.soundfield.propagation.HitPoint;
import com.example.audio.soundfield.propagation.WallReturnSolver;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class LargeVenueResponseTest {
    @Test public void diffuseCaveTailSpreadsAcrossBothEars() {
        var network = new FeedbackDelayNetwork();
        network.configure(48000, 4, 0.72f, 0.035f);
        network.setRoomParams(4, 0.72f, 0.035f, 0.75f, 0.48f, 0.70f, 24f);
        float[] out = new float[2];
        for (int i=0; i<96000; i++) network.process(0, out);
        double[] energy = new double[1000];
        double ll=0, rr=0, lr=0;
        for (int i=0;i<48000;i++) {
            network.process(i == 0 ? 0.5f : 0, out);
            energy[i/48] += out[0]*out[0] + out[1]*out[1];
            if (i >= 7200 && i < 24000) {
                ll += out[0]*out[0]; rr += out[1]*out[1]; lr += out[0]*out[1];
            }
        }
        assertTrue(ll > 0 && rr > 0);
        double correlation = lr / Math.sqrt(ll*rr);
        assertTrue("late stereo correlation="+correlation, Math.abs(correlation)<0.30);
        // Remove the decay slope and look for repeated bursts at drum-roll rates.
        double[] envelope = new double[400];
        for (int i=0; i<envelope.length; i++) {
            int bin = 120+i;
            double sum = 0;
            for (int j=bin-30; j<=bin+30; j++) sum += energy[j];
            envelope[i] = 61*energy[bin]/Math.max(1e-30,sum);
        }
        double strongest = 0;
        for (int lag=24; lag<=110; lag++) {
            int n = envelope.length-lag;
            double x=0, y=0, xx=0, yy=0, xy=0;
            for (int i=0; i<n; i++) {
                double a=envelope[i], b=envelope[i+lag];
                x+=a; y+=b; xx+=a*a; yy+=b*b; xy+=a*b;
            }
            strongest = Math.max(strongest,(xy-x*y/n)/Math.sqrt((xx-x*x/n)*(yy-y*y/n)));
        }
        assertTrue("late energy repetition="+strongest, strongest < 0.48);
    }

    @Test
    public void accumulatedRayLossShortensTheUpperOctaveSelectively() {
        double treble = tailEnergy(8000, 0.45f) / tailEnergy(8000, 1f);
        double mid = tailEnergy(500, 0.45f) / tailEnergy(500, 1f);
        assertTrue("8 kHz energy ratio=" + treble, treble < 0.5);
        assertTrue("500 Hz energy ratio=" + mid, mid > 0.90 && mid < 1.05);
    }

    private static double tailEnergy(int hz, float survival) {
        var network = new FeedbackDelayNetwork();
        network.configure(48000, 4, 0.7f, 0.03f);
        network.setTracedTreble(survival);
        network.setRoomParams(4, 0.7f, 0.03f, 0.7f, 0.6f, 0.72f, 20);
        float[] out = new float[2];
        for (int i = 0; i < 48000; i++) network.process(0, out);
        double energy = 0;
        for (int i = 0; i < 48000; i++) {
            double t = i / 48000.0;
            float drive = i < 4800
                    ? (float) (Math.pow(Math.sin(Math.PI * i / 4800), 2) * Math.sin(2 * Math.PI * hz * t))
                    : 0f;
            network.process(drive, out);
            if (i >= 9600)
                energy += out[0] * out[0] + out[1] * out[1];
        }
        return energy;
    }

    @Test public void dominantFarWallSurvivesPillarAndUsesBothPathLegs() {
        var near = new HitPoint(0, 2,0,0, 2,2,null,Direction.WEST);
        var wall = new HitPoint(0, 24,1,2, 24,24,null,Direction.WEST);
        var other = new HitPoint(0, 24,-1,1, 24,24,null,Direction.WEST);
        var bounce = new HitPoint(1, 1,0,0, 2,1,null,Direction.EAST);
        var planes = WallReturnSolver.discover(List.of(near,wall,bounce,other));
        assertEquals(1,planes.size());
        var plane = planes.getFirst();
        var ear = Vec3d.ZERO;
        var source = new Vec3d(0,0,16);
        var point = WallReturnSolver.specularPoint(plane,ear,source);
        assertEquals(24,point.x,1e-7);
        assertEquals(8,point.z,1e-7);
        assertEquals(Math.hypot(48,16),ear.distanceTo(point)+source.distanceTo(point),1e-6);
        assertEquals(2,WallReturnSolver.specularPoint(plane,ear,new Vec3d(0,0,4)).z,1e-7);
        assertNull(WallReturnSolver.specularPoint(plane,ear,new Vec3d(25,0,5)));
    }

    @Test public void singleWallReturnsOnceOnItsSideAndFlushDropsPendingAudio() {
        var taps = new SpecularEchoes();
        taps.configure(48000);
        var ear = new ListenerState();
        ear.set(0,0,0,0,0);
        var path = List.of(new WallReturnSolver.Return(0,-12,0,0,0.05f,0.3f,1f));
        float[] out = new float[2];
        for (int block=0; block<100; block++) {
            taps.prepare(path,ear,128);
            for (int j=0; j<128; j++) {
                int frame=block*128+j;
                taps.process(frame==0 ? 1 : 0,out);
                if (frame == 2400) {
                    assertTrue(out[1] > 2*out[0] && out[0] > 0);
                } else {
                    assertEquals(0,Math.abs(out[0])+Math.abs(out[1]),1e-7);
                }
            }
        }
        taps.process(1,out);
        taps.clear();
        for (int b=0; b<20; b++) {
            taps.prepare(path,ear,128);
            for (int j=0; j<128; j++) {
                taps.process(0,out);
                assertEquals(0,Math.abs(out[0])+Math.abs(out[1]),0);
            }
        }
    }
}
