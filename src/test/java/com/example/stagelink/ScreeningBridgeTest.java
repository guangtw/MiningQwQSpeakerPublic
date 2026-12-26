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
             var bridge=new ScreeningBridge(2,null,false,true,true)) {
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
