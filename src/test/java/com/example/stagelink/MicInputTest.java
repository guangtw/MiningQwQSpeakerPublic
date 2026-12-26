package com.example.stagelink;

import java.io.*;
import javax.sound.sampled.Mixer;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MicInputTest {
    private static Mixer.Info device(String name) {
        return new Mixer.Info(name,"fixture","test only","1") {};
    }

    @Test(timeout=6000) public void hotPlugKeepsTheChosenHandleAndCannotSilentlySelectItsNamesake() throws Exception {
        var first=device("A");
        var second=device("B");
        var sameName=device("A");
        var mic=new MicInput() {
            volatile List<Mixer.Info> present=List.of(first,second);
            volatile int opens;
            @Override List<Mixer.Info> listInputs() { return present; }
            @Override InputStream open(Mixer.Info selected) {
                opens++;
                return InputStream.nullInputStream();
            }
        };
        long now=System.nanoTime();
        mic.refreshDevices(now).get(2,TimeUnit.SECONDS);
        mic.next();
        assertEquals("A",mic.deviceName());
        mic.present=List.of(second,first);
        mic.refreshDevices(now+3_000_000_000L).get(2,TimeUnit.SECONDS);
        assertEquals("A",mic.deviceName());
        mic.present=List.of(sameName,second);
        mic.refreshDevices(now+6_000_000_000L).get(2,TimeUnit.SECONDS);
        assertTrue(mic.deviceName().contains("断开"));
        mic.renew();
        mic.start(ignored->fail("substitute input"));
        assertFalse(mic.live);
        assertNotNull(mic.failure);
        assertEquals(0,mic.opens);
        mic.stop();
        assertNull(mic.failure);
        mic.next();
        assertEquals("系统默认输入",mic.deviceName());
        mic.next();
        assertEquals("A",mic.deviceName());
    }

    @Test(timeout=6000) public void onlyOneBackgroundScanAndNoRefreshOrCyclingWhileLive() throws Exception {
        var started=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        var threads=new LinkedBlockingQueue<Thread>();
        var options=List.of(device("Left"),device("Right"));
        var mic=new MicInput() {
            @Override List<Mixer.Info> listInputs() {
                threads.add(Thread.currentThread());
                started.countDown();
                try { assertTrue(finish.await(3,TimeUnit.SECONDS)); }
                catch (InterruptedException cancelled) { throw new AssertionError(cancelled); }
                return options;
            }
        };
        long now=System.nanoTime();
        var task=mic.refreshDevices(now);
        assertTrue(started.await(2,TimeUnit.SECONDS));
        assertSame(task,mic.refreshDevices(now+4_000_000_000L));
        finish.countDown();
        task.get(2,TimeUnit.SECONDS);
        assertSame(task,mic.refreshDevices(now+2_999_999_999L));
        mic.next();
        mic.live=true;
        mic.next();
        assertSame(task,mic.refreshDevices(now+4_000_000_000L));
        assertEquals("Left",mic.deviceName());
        assertEquals(1,threads.size());
        assertNotSame(Thread.currentThread(),threads.remove());
    }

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
            @Override InputStream open(Mixer.Info selected) throws Exception {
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

    @Test(timeout=6000) public void keyUpClosesABlockedInputOnceAndOffTheCallerThread() throws Exception {
        var reading=new CountDownLatch(1);
        var closed=new CountDownLatch(1);
        var closedBy=new LinkedBlockingQueue<Thread>();
        var worker=new LinkedBlockingQueue<Thread>();
        var closes=new AtomicInteger();
        var mic=new MicInput() {
            @Override InputStream open(Mixer.Info selected) {
                worker.add(Thread.currentThread());
                return new InputStream() {
                    @Override public int read() throws IOException {
                        reading.countDown();
                        try {
                            if (!closed.await(3,TimeUnit.SECONDS)) throw new IOException("driver was left open");
                            return -1;
                        } catch(InterruptedException e) { throw new IOException(e); }
                    }
                    @Override public void close() {
                        closes.incrementAndGet();
                        closedBy.add(Thread.currentThread());
                        closed.countDown();
                    }
                };
            }
        };
        var published=new LinkedBlockingQueue<byte[]>();
        mic.renew();
        mic.start(published::add);
        assertTrue(reading.await(2,TimeUnit.SECONDS));
        mic.stop();
        mic.stop();
        var capture=worker.remove();
        capture.join(2000);
        assertFalse(capture.isAlive());
        assertEquals(1,closes.get());
        assertNotSame(Thread.currentThread(),closedBy.remove());
        assertTrue(published.isEmpty());
        assertNull(mic.failure);
    }
}
