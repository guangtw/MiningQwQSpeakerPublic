package com.example.audio.soundfield;

import org.junit.Test;
import static org.junit.Assert.*;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import com.example.audio.soundfield.dsp.LookaheadLimiter;
import javax.sound.sampled.SourceDataLine;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import java.nio.file.Path;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class PipelineLifecycleTest {
    static Field field(Object obj,String key) throws Exception {
        var f=obj.getClass().getDeclaredField(key); f.setAccessible(true); return f;
    }
    static Object get(Object obj,String key) throws Exception {return field(obj,key).get(obj);}

    @Test(timeout=10000) public void deviceLossDetachesAndClosesOffThreadWithoutAdvancingTheClock() throws Exception {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider(){
            @Override public Path getLaunchDirectory(){return Path.of("test-game").toAbsolutePath();}
        });
        for (String reason:List.of("closed","throw","stalled","negative","partialFrame","full")) {
            var pipe=new SoundfieldPipeline(null,null);
            var mixer=(SoundfieldRenderer)get(pipe,"mixer");
            var closed=new CountDownLatch(1);
            var thread=new AtomicReference<Thread>();
            SourceDataLine line=(SourceDataLine)Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{SourceDataLine.class},(proxy,method,a)->switch (method.getName()) {
                        case "close" -> {thread.set(Thread.currentThread());closed.countDown();yield null;}
                        case "isOpen" -> !reason.equals("closed");
                        case "getBufferSize" -> 8192;
                        case "available" -> reason.equals("full") ? 0 : 8192;
                        case "write" -> switch (reason) {
                            case "throw" -> throw new IllegalStateException("simulated removal");
                            case "negative" -> -1;
                            case "partialFrame" -> 3;
                            default -> 0;
                        };
                        default -> null;
                    });
            mixer.open(48000f,2,true,true);
            field(pipe,"line").set(pipe,line);
            field(pipe,"queuedMs").setInt(pipe,100);
            ((AtomicBoolean)get(pipe,"sessionOpen")).set(true);
            pipe.clock().start();
            pipe.processBuses(List.of(new SoundfieldRenderer.PcmBus(new byte[512],Set.of())),128,null);
            assertFalse(reason,pipe.isSessionOpen());
            assertFalse(pipe.clock().isRunning());
            assertEquals(0,pipe.clock().getAbsoluteSamples());
            assertEquals(0,pipe.queuedMs());
            assertEquals(1,pipe.droppedChunkCount());
            assertTrue(reason,closed.await(2,TimeUnit.SECONDS));
            assertNotSame(thread.get(),Thread.currentThread());
            assertTrue(thread.get().isDaemon());
        }
    }
    @Test(timeout = 8000) public void oldDeviceCannotResetNewMixerAndZeroWritesTerminate() throws Exception {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider(){
            @Override public Path getLaunchDirectory(){return Path.of("test-game").toAbsolutePath();}
        });
        var pipe=new SoundfieldPipeline(null,null);
        var mixer=(SoundfieldRenderer)get(pipe,"mixer");
        var opened=(AtomicBoolean)get(pipe,"sessionOpen");
        var closing=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var writes=new AtomicInteger();
        var closer=new AtomicReference<Thread>();
        SourceDataLine stub=(SourceDataLine)Proxy.newProxyInstance(PipelineLifecycleTest.class.getClassLoader(),new Class<?>[]{SourceDataLine.class},
            (proxy,method,a)->switch(method.getName()){
                case "close" -> { closer.set(Thread.currentThread()); closing.countDown(); release.await(4,TimeUnit.SECONDS); yield null; }
                case "isOpen" -> true;
                case "getBufferSize","available" -> 8192;
                case "write" -> {writes.incrementAndGet(); yield 0;}
                default -> null;
            });
        field(pipe,"line").set(pipe,stub); opened.set(true);
        pipe.end();
        if (!closing.await(3,TimeUnit.SECONDS)) throw new AssertionError();
        synchronized(pipe){
            mixer.open(48000f,2,true,true);

            release.countDown();
            field(pipe,"generation").setLong(pipe, (long)get(pipe,"generation")+1);
        }
        closer.get().join(2000);
        assertEquals(48000f,(float)get(mixer,"rate"),0f);
        mixer.open(48000f,2,true,true);
        field(pipe,"line").set(pipe,stub); opened.set(true);
        Thread writer=Thread.ofPlatform().daemon().start(()->pipe.processBuses(List.of(new SoundfieldRenderer.PcmBus(new byte[512], Set.of())),128,null));
        for(int i=0; i<200 && writes.get()==0;i++) Thread.sleep(10);
        if(writes.get()==0) throw new AssertionError();
        pipe.end();
        Thread flusher=Thread.ofPlatform().daemon().start(pipe::flushPlayback);
        try {
            writer.join(1200);
            flusher.join(1200);
            assertFalse(writer.isAlive());
            assertFalse(flusher.isAlive());
        } finally {
            writer.interrupt();
            flusher.interrupt();
        }
    }
}
