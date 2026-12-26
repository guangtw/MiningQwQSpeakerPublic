package com.example.stagelink;

import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.net.URI;
import java.util.Map;
import java.util.Properties;

import static com.example.stagelink.BroadcastRelayProvider.Track.*;
import static com.example.stagelink.BroadcastRelayProvider.*;
import static org.junit.Assert.*;

public class BroadcastRelayTest {
    @Test public void explicitServiceWithCredentialsAndFiniteSeats() {
        var p = new Properties();
        assertNull(create(p));
        p.setProperty("relay.baseUrl","http://127.0.0.1:8889");
        assertNull(create(p));
        p.setProperty("relay.user","stage");
        p.setProperty("relay.password","local test");
        assertEquals(50,create(p).capacity);
        p.setProperty("relay.capacity","101");
        assertNull(create(p));
        p.setProperty("relay.capacity","100");
        p.setProperty("relay.baseUrl","http://relay.example");
        assertNull(create(p));
        p.setProperty("relay.baseUrl","https://relay.example/show/");
        assertEquals(100,create(p).capacity);
        for (var invalid : new String[]{"file:///tmp/","https://u:p@test.me/","https://relay.example/?secret","https://relay.example/../show"}) {
            p.setProperty("relay.baseUrl",invalid);
            assertNull(create(p));
        }
    }

    @Test public void deleteIsBoundToOneStreamAndOrigin() {
        URI base=URI.create("https://relay.example:8443/mq-ab/whip");
        assertEquals(URI.create(base+"/ff0"),sessionUrl(base,"/mq-ab/whip/ff0"));
        for (var bad : new String[]{"//other.test/mq-ab/whip/id","http://relay.example:8443/mq-ab/whip/id",
                "https://relay.example/mq-ab/whip/id","/mq-cd/whip/id","/mq-ab/whep/id",
                "/mq-ab/whip/%2e%2e","/mq-ab/whip/..","/mq-ab/whip/a?cmd","/mq-ab/whip/a/b"})
            assertNull(sessionUrl(base,bad));
    }

    @Test public void perSeatNegotiationMustMatchAuthorizedTrack() {
        String a="v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n";
        String v="v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n";
        String av=a+v.substring(5);
        assertEquals(a,offer(description(a),AUDIO).sdp());
        assertEquals(v,offer(description(v),VIDEO).sdp());
        assertEquals(av,offer(description(av),PUBLISH).sdp());
        assertThrows(IllegalArgumentException.class,()->offer(description(av),AUDIO));
        assertThrows(IllegalArgumentException.class,()->offer(description(a),PUBLISH));
        assertThrows(IllegalArgumentException.class,()->offer(description(a),VIDEO));
        assertThrows(IllegalArgumentException.class,()->offer(description(v+"m=application 9 UDP"),PUBLISH));
    }

    @Test public void onlyTheVideoSeatMayEchoItsBoundedLeaseCounter() {
        String v="v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n";
        var gson=new Gson();
        var legacy=offer(description(v),VIDEO);
        assertNull(legacy.viewId());
        assertFalse(legacy.answer(v).contains("viewId"));
        for (String id:new String[]{"v","v1","v310"}) {
            String input=gson.toJson(new Description("offer",v,id));
            var request=offer(input,VIDEO);
            assertEquals(v,request.sdp());
            assertEquals(new Description("answer",v,id),gson.fromJson(request.answer(v),Description.class));
            assertThrows(IllegalArgumentException.class,()->offer(input,PUBLISH));
        }
        for (String id:new String[]{"a","", "v0", "v-1", "v012", "v12345678901", "v1|opaque"})
            assertThrows(IllegalArgumentException.class,()->offer(gson.toJson(new Description("offer",v,id)),VIDEO));
    }

    private static String description(String sdp) {
        return new Gson().toJson(Map.of("type","offer","sdp",sdp));
    }

    @Test public void viewerKnowsTheRenditionAndTrustBoundaryBeforeConsent() {
        var direct = new Screening.Notice(BlockPos.ORIGIN,"Player",4,3,8);
        var hall = new Screening.Notice(BlockPos.ORIGIN,"Player",4,99,100);
        var silent = new Screening.Notice(BlockPos.ORIGIN,"Player",4,4,50,false);
        assertFalse(direct.relay());
        assertTrue(hall.relay());
        assertNotEquals(direct.trustKey(),hall.trustKey());
        assertArrayEquals(new int[]{0,1,2,3,4},direct.options());
        assertArrayEquals(new int[]{0,4},hall.options());
        assertArrayEquals(new int[]{4},silent.options());
        assertEquals(silent,Screening.Notice.read(silent.encode()));
        assertEquals(0,hall.choice(0));
        assertEquals(4,silent.choice(0));
        assertThrows(IllegalArgumentException.class,()->Screening.Notice.read("0|a|2|0|101"));
    }
}
