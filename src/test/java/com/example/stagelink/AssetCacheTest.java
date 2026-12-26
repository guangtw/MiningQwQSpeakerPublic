package com.example.stagelink;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class AssetCacheTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();

    private static byte[] audio() {
        byte[] out=new byte[4096];
        System.arraycopy("RIFF0000WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,out,0,16);
        return out;
    }

    private static Asset address() throws IOException {
        return Asset.inspect(new ByteArrayInputStream(audio()),"wav");
    }

    private AssetCache cache() { return new AssetCache(folder.getRoot().toPath(),2L<<30); }

    @Test public void badHeadersAndWrongBodiesAreBothRepairable() throws Exception {
        var cache=cache();
        var key=address();
        var changed=audio();
        changed[42]=99;
        for (byte[] bad:new byte[][]{new byte[0],Arrays.copyOf(audio(),5),new byte[4096],changed}) {
            Files.write(cache.file(key),bad);
            Files.setLastModifiedTime(cache.file(key),FileTime.fromMillis(1_000_000));
            assertThrows(Asset.InvalidContent.class,()->cache.verified(key,false));
            assertFalse(Files.exists(cache.file(key)));
            var part=Files.write(cache.temp(),audio());
            cache.receive(part,key,()->false);
            assertFalse(Files.exists(part));
            assertTrue(cache.known(key));
            assertArrayEquals(audio(),Files.readAllBytes(cache.verified(key,false)));
        }
    }

    @Test public void validDeliveryCanReplaceAnInvalidEntryAndBadDeliveryCannotReplaceGoodData() throws Exception {
        var cache=cache();
        var key=address();
        Files.write(cache.file(key),new byte[6]);
        cache.receive(Files.write(cache.temp(),audio()),key,()->false);
        var part=Files.write(cache.temp(),new byte[128]);
        assertThrows(Asset.InvalidContent.class,()->cache.receive(part,key,()->false));
        assertArrayEquals(audio(),Files.readAllBytes(cache.verified(key,true)));
        assertTrue(Files.isRegularFile(part)); // the transfer owns cleanup on failure
    }

    @Test public void anUnchangedTimestampIsNotPermissionToShareUnverifiedBytes() throws Exception {
        var cache=cache();
        var key=address();
        cache.receive(Files.write(cache.temp(),audio()),key,()->false);
        var p=cache.file(key);
        FileTime time=Files.getLastModifiedTime(p);
        var changed=audio();
        changed[45]=1;
        Files.write(p,changed);
        Files.setLastModifiedTime(p,time);
        assertThrows(Asset.InvalidContent.class,()->cache.verified(key,true));
        assertFalse(Files.exists(p));
        assertFalse(cache.known(key));
    }

    @Test public void cancellationDuringVerificationAndBeforePublicationBothLeaveNoCache() throws Exception {
        var cache=cache();
        var key=address();
        for (int stop=1; stop<=3; stop++) {
            var part=Files.write(cache.temp(),audio());
            var checks=new AtomicInteger();
            int at=stop;
            assertThrows(InterruptedIOException.class,()->cache.receive(part,key,()->checks.incrementAndGet()>=at));
            assertFalse(Files.exists(cache.file(key)));
            assertTrue(Files.exists(part));
            assertFalse(cache.known(key));
            Files.delete(part);
        }
    }

    @Test public void simultaneousDeliveriesPublishOneVerifiedFile() throws Exception {
        var cache=cache();
        var key=address();
        var start=new CountDownLatch(1);
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks=new java.util.ArrayList<Future<Void>>();
            for(int i=0;i<6;i++) {
                var part=Files.write(cache.temp(),audio());
                tasks.add(workers.submit(()->{
                    start.await();
                    cache.receive(part,key,()->false);
                    return null;
                }));
            }
            start.countDown();
            for (var task:tasks) task.get(5,TimeUnit.SECONDS);
        }
        try (var files=Files.list(folder.getRoot().toPath())) { assertEquals(1,files.count()); }
        assertArrayEquals(audio(),Files.readAllBytes(cache.verified(key,true)));
    }

    @Test public void neverPublishAPartThatChangedWhileDecoding() throws Exception {
        var cache=cache();
        var key=address();
        var part=Files.write(cache.temp(),audio());
        var incoming=cache.prepare(part,"wav");
        assertEquals(key,incoming.key());
        Files.write(part,new byte[64]);
        assertThrows(IOException.class,()->cache.commit(incoming,()->false));
        assertFalse(Files.exists(cache.file(key)));
        assertFalse(cache.known(key));
        assertThrows(IOException.class,()->cache.prepare(Files.write(folder.getRoot().toPath().resolve("source.wav"),audio()),"wav"));
    }

    @Test public void aValidDuplicateRepairsSilentDamageWithoutRelyingOnMtime() throws Exception {
        var cache=cache();
        var key=address();
        cache.receive(Files.write(cache.temp(),audio()),key,()->false);
        var p=cache.file(key);
        FileTime time=Files.getLastModifiedTime(p);
        Files.write(p,new byte[audio().length]);
        Files.setLastModifiedTime(p,time);
        cache.receive(Files.write(cache.temp(),audio()),key,()->false);
        assertArrayEquals(audio(),Files.readAllBytes(p));
        assertTrue(cache.known(key));
    }

    @Test public void quotaAndNonRegularEntriesFailWithoutReplacement() throws Exception {
        var cache=new AssetCache(folder.getRoot().toPath(),audio().length-1);
        var key=address();
        var part=Files.write(cache.temp(),audio());
        assertThrows(IOException.class,()->cache.receive(part,key,()->false));
        assertFalse(Files.exists(cache.file(key)));
        Files.createDirectory(cache.file(key));
        assertThrows(IOException.class,()->cache().receive(part,key,()->false));
        assertTrue(Files.isDirectory(cache.file(key)));
        assertFalse(cache.known(key));
    }
}
