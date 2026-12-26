package com.example.stagelink;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** No device access. Render the full PCM blocks through deterministic, changing echo paths. */
public class VoiceCleanupTest {
    private static void put(byte[] frame,int offset,double sample) {
        int value=Math.clamp(Math.round(32768*sample),-32768,32767);
        frame[offset]=(byte)value;
        frame[offset+1]=(byte)(value>>8);
    }
    private static double read(byte[] b,int i) {
        return ((b[2*i]&255)+(b[2*i+1]<<8))/32768.0;
    }
    private static double db(double a,double b) { return 10*Math.log10(Math.max(1e-12,a)/Math.max(1e-12,b)); }

    @Test public void delayedSpeakerPlaybackAndUnrelatedVocal() {
        var rng=new Random(397);
        var echo=new SpeakerEcho();
        double[] mix=new double[960*300];
        double raw=0, after=0, vocal=0, vocalError=0, recovered=0, room=0;
        double filtered=0;
        for (int frame=0;frame<300;frame++) {
            byte[] out=new byte[3840], in=new byte[1920];
            int delay=frame<180 ? 3471 : 5318;
            for (int i=0;i<960;i++) {
                int n=frame*960+i;
                filtered=.81*filtered+.19*(rng.nextDouble()-.5);
                double v=mix[n]=.86*filtered+.035*Math.sin(.012*n);
                put(out,i*4,v);
                put(out,i*4+2,v);
                double bounced=n<delay+108 ? 0 : .43*mix[n-delay]+.14*mix[n-delay-108];
                double voice=frame>=100 && frame<150 ? .11*Math.sin(n*.083)+.018*Math.cos(n*.031) : 0;
                put(in,i*2,voice+bounced);
                if (frame>=50 && frame<100) raw+=bounced*bounced;
                if (frame>=230) room+=bounced*bounced;
            }
            // The production output path writes 512-frame chunks, often a short tail.
            echo.offer(out,0,2048,48000);
            echo.offer(out,2048,1792,48000);
            echo.process(in);
            for(int i=0;i<960;i++) {
                double sample=read(in,i);
                if (frame>=50 && frame<100) after+=sample*sample;
                if (frame>=230) recovered+=sample*sample;
                if (frame>=100 && frame<150) {
                    int n=frame*960+i;
                    double target=.11*Math.sin(n*.083)+.018*Math.cos(n*.031);
                    vocal+=target*target;
                    vocalError+=Math.pow(target-sample,2);
                }
            }
        }
        System.out.printf("echo before move %.2f dB, after %.2f dB, double talk error %.2f dB%n",
                db(raw,after),db(room,recovered),db(vocalError,vocal));
        assertTrue("attenuate delayed playback",db(raw,after)>18);
        assertTrue("recover after path change",db(room,recovered)>18);
        assertTrue("retain unrelated foreground",db(vocalError,vocal)<-22);
    }

    @Test public void cleanupAttenuatesStationaryBedAndKeepsVowel() {
        var ns=new VoiceDenoiser();
        var rng=new Random(729);
        double noise=0, clean=0, vocal=0, energy=0;
        for (int frame=0;frame<180;frame++) {
            byte[] in=new byte[1920];
            for (int i=0;i<960;i++) {
                double x=(rng.nextDouble()-.5)*.02;
                if(frame>=85 && frame<125) noise+=x*x;
                if(frame>=140) x+=.12*Math.sin(2*Math.PI*440*i/48000+2*Math.PI*frame*8.8);
                if(frame>=145) vocal+=x*x;
                put(in,i*2,x);
            }
            ns.process(in);
            for (int i=0;i<960;i++) {
                double value=read(in,i);
                if(frame>=85 && frame<125) clean+=value*value;
                if(frame>=145) energy+=value*value;
            }
        }
        System.out.printf("noise decrease %.2f dB, voiced change %.2f dB%n",db(noise,clean),db(energy,vocal));
        assertTrue(db(noise,clean)>6);
        assertEquals(0,db(energy,vocal),.6);
    }

    @Test public void differentDeviceRateDoesNotSuppressAnUnrelatedInput() {
        var rng=new Random(518);
        var echo=new SpeakerEcho();
        double signal=0,error=0;
        for (int frame=0;frame<160;frame++) {
            byte[] out=new byte[882*4], mic=new byte[960*2];
            for(int i=0;i<882;i++) {
                double x=.48*(rng.nextDouble()-.5);
                put(out,i*4,x);put(out,i*4+2,x);
            }
            for(int i=0;i<960;i++) put(mic,i*2,.09*Math.sin(i*.025)+.045*Math.sin(i*.202));
            var original=mic.clone();
            echo.offer(out,0,out.length,44100);
            echo.process(mic);
            for(int i=0;i<960;i++) {
                double x=read(original,i),delta=read(mic,i)-x;
                signal+=x*x;
                error+=delta*delta;
            }
        }
        assertTrue("unrelated near-end speech must survive",db(error,signal)<-45);
    }

    @Test public void withoutOutputReferenceInputIsBitExact() {
        var echo=new SpeakerEcho();
        byte[] speech=new byte[1920];
        new Random(900).nextBytes(speech);
        var expected=speech.clone();
        for(int i=0;i<50;i++) echo.process(speech);
        assertArrayEquals(expected,speech);
    }
}
