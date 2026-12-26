package com.example.stagelink;

import org.junit.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.Assert.*;

public class ScreeningBridgeTest {
    @Test(timeout=10000) public void localControlRepliesFlushWhileIdlePollsCanReuseTheirSocket() throws Exception {
        try (var http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .proxy(HttpClient.Builder.NO_PROXY).build();
             var bridge=ScreeningBridge.host(true)) {
            var request=HttpRequest.newBuilder(bridge.page().resolve("events"))
                    .header("X-StageLink","1").timeout(Duration.ofSeconds(5)).GET().build();
            var poll=http.send(request,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,poll.statusCode());
            assertEquals("[]",poll.body());
            assertFalse(poll.headers().allValues("Connection").contains("close"));
            bridge.post("video",java.util.UUID.randomUUID(),"1");
            bridge.post(Screening.KEYFRAME,java.util.UUID.randomUUID(),"");
            var control=http.send(request,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,control.statusCode());
            assertTrue(control.headers().allValues("Connection").contains("close"));
            assertTrue(control.body().contains("video"));
            assertTrue(control.body().contains(Screening.KEYFRAME));
            assertEquals("no-store",control.headers().firstValue("Cache-Control").orElse(""));
            assertEquals(204,post(http,bridge,"route",true));
        }
    }

    @Test public void onlyTheCurrentVideoAnswerMayAdvanceAKeyframe() throws Exception {
        try (var viewer=ScreeningBridge.receiver(2,true,true)) {
            var seat=java.util.UUID.randomUUID();
            viewer.grant(new Screening.Patch(net.minecraft.util.math.BlockPos.ORIGIN,80,
                    java.util.Set.of(),java.util.Set.of()),true,false);
            var tagged=new BroadcastRelayProvider.Description("offer","","v1");
            var old=new BroadcastRelayProvider.Description("offer","","v");
            String ack=tagged.answer("v=0\r\n");
            assertFalse(viewer.relayAnswer(seat,"v|"+old.answer("v=0\r\n")));
            viewer.video(false,true);
            assertFalse(viewer.relayAnswer(seat,"v|"+ack));
            viewer.video(true,true);
            assertFalse(viewer.relayAnswer(seat,"v|"+old.answer("v=0\r\n")));
            assertFalse(viewer.relayAnswer(seat,"a|"+ack));
            assertFalse(viewer.relayAnswer(seat,"v|{}"));
            assertFalse(viewer.relayAnswer(seat,"v|"+tagged.answer("invalid")));
            assertEquals(0,viewer.videoAnswerNs);
            assertTrue(viewer.relayAnswer(seat,"v|"+ack));
            assertNotEquals(0,viewer.videoAnswerNs);
            assertFalse(viewer.relayAnswer(seat,"v|"+ack));
            viewer.video(false,false);
            viewer.video(true,false);
            var legacy=new BroadcastRelayProvider.Description("offer","",null);
            assertFalse(viewer.relayAnswer(seat,"v|"+legacy.answer("v=0\r\n")));
            assertNotEquals(0,viewer.videoAnswerNs);
        }
    }

    @Test(timeout=12000) public void localPageHasNoMediaOrConfigurationUntilServerGrant() throws Exception {
        try (var http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
             var bridge=ScreeningBridge.receiver(2,true,true)) {
            var page=HttpRequest.newBuilder(bridge.page()).GET().build();
            var response=http.send(page,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());
            assertTrue(response.body().contains("viewer.js"));
            assertFalse(response.body().contains("host.js"));
            assertTrue(response.headers().firstValue("Permissions-Policy").orElse("").contains("microphone=()"));
            assertEquals(403,post(http,bridge,"offer",true));
            assertNull(bridge.next());
            assertNull(bridge.audio);
            var config=HttpRequest.newBuilder(bridge.page().resolve("config")).timeout(Duration.ofSeconds(7))
                    .header("X-StageLink","1").GET().build();
            var pending=http.send(config,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,pending.statusCode());
            assertEquals("{\"pending\":true}",pending.body());
            assertTrue(bridge.matches(2,true,true));
            assertFalse(bridge.matches(2,false,true));
            assertFalse(bridge.matches(1,true,true));
            assertFalse(bridge.matches(2,true,false));
            assertEquals(0,bridge.grantedNs);
            var patch=new Screening.Patch(net.minecraft.util.math.BlockPos.ORIGIN,80,java.util.Set.of(),java.util.Set.of());
            bridge.grant(patch,true,false);
            assertTrue(bridge.grantedNs>=bridge.pageRequestNs);
            assertNotNull(bridge.audio);
            assertFalse(bridge.matches(2,true,true));
            assertEquals(204,post(http,bridge,"offer",true));
            assertEquals("offer",bridge.next().type());
            assertThrows(IllegalStateException.class,()->bridge.grant(patch,false,true));
        }
    }

    @Test(timeout=10000) public void staleVideoCannotStartAReplacementDelayHistory() throws Exception {
        try (var http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
             var bridge=ScreeningBridge.receiver(2,true,true)) {
            var patch=new Screening.Patch(net.minecraft.util.math.BlockPos.ORIGIN,80,java.util.Set.of(),java.util.Set.of());
            bridge.grant(patch,true,false);
            assertTrue(bridge.currentVideo("v"));
            assertFalse(bridge.awaitingReplacement());
            phase(http,bridge,"frame");
            assertNotEquals(0,bridge.firstVideoFrameNs);
            for (int i=1;i<=3;i++) {
                String id="v"+i,previous=i==1?"":"-v"+(i-1);
                bridge.video(false,true);
                assertFalse(bridge.currentVideo(""));
                assertFalse(bridge.currentVideo(id));
                bridge.video(true,true);
                assertFalse(bridge.currentVideo("v"));
                assertTrue(bridge.currentVideo(id));
                assertTrue(bridge.awaitingReplacement());
                phase(http,bridge,"video"+previous);
                phase(http,bridge,"frame"+previous);
                assertEquals(0,bridge.videoTrackNs);
                assertEquals(0,bridge.firstVideoFrameNs);
                phase(http,bridge,"video-"+id);
                phase(http,bridge,"frame-"+id);
                assertTrue(bridge.videoTrackNs>=bridge.resubscribeNs);
                assertTrue(bridge.firstVideoFrameNs>=bridge.videoTrackNs);
                assertTrue(bridge.awaitingReplacement());
                bridge.worldFrameNs=System.nanoTime();
                assertFalse(bridge.awaitingReplacement());
            }
        }
    }

    @Test public void manualSavingDoesNotWaitForTheFocusPollOrDropTheSeat() throws Exception {
        var messages=new ArrayList<StageSignal>();
        var client=new ScreeningClient(messages::add);
        var seat=java.util.UUID.randomUUID();
        try (var viewer=ScreeningBridge.receiver(2,true,true)) {
            viewer.grant(new Screening.Patch(net.minecraft.util.math.BlockPos.ORIGIN,80,
                    java.util.Set.of(),java.util.Set.of()),true,false);
            var fields=java.util.Map.of("viewer",viewer,"seat",seat,"wanted",2,"connected",true,"relayed",true);
            for (var entry:fields.entrySet()) {
                var field=ScreeningClient.class.getDeclaredField(entry.getKey());
                field.setAccessible(true);
                field.set(client,entry.getValue());
            }
            client.toggleSaving();
            assertTrue(client.saving());
            assertEquals(List.of(new StageSignal(StageSignal.Kind.FILM_VIDEO,seat,"0")),messages);
            client.toggleSaving();
            assertFalse(client.saving());
            assertEquals(2,messages.size());
            assertEquals(new StageSignal(StageSignal.Kind.FILM_VIDEO,seat,"1"),messages.getLast());
            assertTrue(viewer.currentVideo("v1"));
            assertTrue(viewer.awaitingReplacement());
            assertTrue(client.watching());
        }
    }

    @Test(timeout=10000) public void localStandbyCannotPublishOrOutliveTheGenerationOrPolicy() throws Exception {
        try (var http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
             var bridge=ScreeningBridge.receiver(2,true,true)) {
            assertNull(bridge.video(false,true));
            assertEquals(403,standby(http,bridge,"v1","before-grant"));
            bridge.grant(new Screening.Patch(net.minecraft.util.math.BlockPos.ORIGIN,80,
                    java.util.Set.of(),java.util.Set.of()),true,false);
            assertNull(bridge.video(false,true));
            assertEquals(204,standby(http,bridge,"v2","wrong"));
            assertEquals(204,standby(http,bridge,"v1","first"));
            assertEquals(204,standby(http,bridge,"v1","duplicate"));
            assertNull(bridge.next());
            assertEquals(0,bridge.videoOfferNs);
            assertEquals("first",bridge.video(true,true));
            assertTrue(bridge.currentVideo("v1"));
            assertEquals(bridge.resubscribeNs,bridge.videoOfferNs);
            assertEquals(204,standby(http,bridge,"v1","late"));
            assertNull(bridge.video(false,true));
            assertEquals(204,standby(http,bridge,"v2","discard"));
            assertNull(bridge.video(true,false));
            assertNull(bridge.video(false,false));
            assertEquals(204,standby(http,bridge,"v3","other-ice"));
            assertNull(bridge.video(true,true));
            assertNull(bridge.next());
        }
    }

    private static int standby(HttpClient http, ScreeningBridge bridge, String id, String draft) throws Exception {
        var request=HttpRequest.newBuilder(bridge.page().resolve("event"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin","http://"+bridge.page().getAuthority())
                .header("X-StageLink","1")
                .POST(HttpRequest.BodyPublishers.ofString(new com.google.gson.Gson().toJson(
                        new ScreeningBridge.Event("standby",id,draft)))).build();
        return http.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void phase(HttpClient http, ScreeningBridge bridge, String stage) throws Exception {
        var request=HttpRequest.newBuilder(bridge.page().resolve("phase-"+stage))
                .timeout(Duration.ofSeconds(3)).header("X-StageLink","1").GET().build();
        assertEquals(204,http.send(request,HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test public void cancelledLocalPageCannotAcceptALateGrant() throws Exception {
        var bridge=ScreeningBridge.receiver(1,true,true);
        bridge.close();
        assertFalse(bridge.matches(1,true,true));
        assertThrows(IllegalStateException.class,()->bridge.grant(null,false,true));
        assertNull(bridge.audio);
    }

    private static int post(HttpClient http, ScreeningBridge bridge, String type, boolean sameOrigin) throws Exception {
        var request=HttpRequest.newBuilder(bridge.page().resolve("event"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin",sameOrigin ? "http://"+bridge.page().getAuthority() : "https://example.invalid")
                .header("X-StageLink","1")
                .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\""+type+"\",\"id\":\"v\",\"body\":\"\"}"))
                .build();
        return http.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test(timeout=10000) public void negotiationWakesOnceAndNeverRevivesACancelledBridge() throws Exception {
        // Host mode exercises the same loopback HTTP implementation without
        // starting Chromium, opening any media device or using an external URL.
        try (var http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
             var bridge=ScreeningBridge.host(true)) {
            var client=new LinkedBlockingQueue<Runnable>();
            var delivered=new ArrayList<String>();
            bridge.wakeOnSignal(client::add,source->{
                ScreeningBridge.Event event;
                while ((event=source.next())!=null) delivered.add(event.type());
            });
            assertEquals(403,post(http,bridge,"offer",false));
            assertEquals(204,post(http,bridge,"route",true));
            assertTrue(client.isEmpty());
            assertEquals(204,post(http,bridge,"offer",true));
            assertEquals(204,post(http,bridge,"answer",true));
            assertEquals(204,post(http,bridge,"keyframe",true));
            assertEquals(1,client.size());
            client.remove().run();
            assertEquals(List.of("route","offer","answer","keyframe"),delivered);
            assertEquals(204,post(http,bridge,"keyframe",true));
            assertEquals(1,client.size());
            bridge.close();
            client.remove().run();
            assertNull(bridge.next());
            assertEquals(4,delivered.size());
        }
    }
}
