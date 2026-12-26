package com.example.stagelink;

import java.io.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MicInputTest {
    static byte[] pcm(double frequency,int amplitude) {
        var result=new byte[1920];
        for(int n=0;n<960;n++) {
            int v=(int)(amplitude*Math.sin(2*Math.PI*frequency*n/48000));
            result[n*2]=(byte)v;
            result[n*2+1]=(byte)(v>>8);
        }
        return result;
    }

    @Test public void gateAndLimiterKeepSilenceAndHeadroom() {
        var strip=new MicInput.Strip();
        assertEquals(0,strip.process(pcm(300,80),100,45));
        assertTrue(strip.process(pcm(450,9000),100,45)>20);
        assertTrue(strip.process(pcm(450,32000),200,45)<=94);
        for(int i=0;i<25;i++) strip.process(pcm(300,0),100,45);
        assertEquals(0,strip.process(pcm(300,80),100,45));
    }

    @Test public void lateCaptureCannotPublishAfterKeyUp() throws Exception {
        var started=new CountDownLatch(1);
        var exit=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var mic=new MicInput() {
            @Override InputStream open() throws Exception {
                started.countDown();
                release.await();
                return new ByteArrayInputStream(pcm(440,11000)) {
                    @Override public void close() {exit.countDown();}
                };
            }
        };
        var output=new LinkedBlockingQueue<byte[]>();
        mic.renew();
        mic.start(output::add);
        assertTrue(started.await(2,TimeUnit.SECONDS));
        mic.stop();
        release.countDown();
        assertTrue(exit.await(2,TimeUnit.SECONDS));
        assertFalse(mic.live);
        assertTrue(output.isEmpty());
    }
}
