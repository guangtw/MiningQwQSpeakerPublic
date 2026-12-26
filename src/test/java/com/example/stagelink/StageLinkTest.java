package com.example.stagelink;

import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.UUID;
import static org.junit.Assert.*;

public class StageLinkTest {
    private static final String KEY = "asset://" + "b".repeat(64) + ".wav";

    @Test public void exactAddressesOnly() {
        assertTrue(Asset.valid(KEY));
        assertFalse(Asset.valid(KEY+"?part"));
        assertFalse(Asset.valid(KEY+"/../../music.wav"));
        assertFalse(Asset.valid(KEY.toUpperCase()));
        assertFalse(Asset.valid(KEY.replace("wav","exe")));
        assertFalse(Asset.acceptable("123",KEY,1000));
        assertFalse(Asset.acceptable(new Asset(KEY).id(),"https://example.org",1000));
        assertFalse(Asset.acceptable(new Asset(KEY).id(),KEY,0));
        assertTrue(Asset.acceptable(new Asset(KEY).id(),KEY,5000));
        assertTrue(Asset.acceptable("123","https://example.org",0));
    }

    @Test public void validatesMagicAndWholeDigest() throws Exception {
        byte[] wav = "RIFFxxxxWAVEfmt test".getBytes();
        Asset key = Asset.inspect(new ByteArrayInputStream(wav),"wav");
        assertThrows(IOException.class,() -> Asset.inspect(new ByteArrayInputStream(wav),"mp3"));
        wav[wav.length-1]++;
        assertNotEquals(key,Asset.inspect(new ByteArrayInputStream(wav),"wav"));
        assertThrows(IOException.class,() -> Asset.inspect(new ByteArrayInputStream(new byte[4]),"wav"));
    }

    @Test public void clockRejectsReplaysAndPrefersShortestRoundTrip() {
        StageClock clock = new StageClock();
        UUID first = clock.ping(1000);
        clock.pong(first,800,1200);
        assertEquals(300L,clock.offset().longValue());
        clock.pong(clock.ping(1500),1005,1510);
        clock.pong(clock.ping(1700),1500,1800);
        clock.pong(first,100,1701);
        assertEquals(500L,clock.offset().longValue());
        clock.resample();
        clock.pong(clock.ping(2000),2100,2040);
        assertEquals(-80L,clock.offset().longValue());
    }

    @Test public void signalLimitsCountBytes() {
        var packet = new StageSignal(StageSignal.Kind.OFFER,UUID.randomUUID(),"a".repeat(16384));
        var buf = new PacketByteBuf(Unpooled.buffer());
        try {
            StageSignal.CODEC.encode(buf,packet);
            assertEquals(packet,StageSignal.CODEC.decode(buf));
        } finally { buf.release(); }
        assertThrows(IllegalArgumentException.class,() ->
            new StageSignal(StageSignal.Kind.OFFER,UUID.randomUUID(),"声".repeat(6000)));
    }
}
