package com.example.stagelink;

import org.junit.Test;

import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;
import static com.example.stagelink.IceServerProvider.*;

public class IceServerProviderTest {
    @Test public void temporaryLeaseMatchesIndependentTurnRestVector() throws Exception {
        Properties p=new Properties();
        p.setProperty("turn.secret","qa-only-shared-secret");
        assertNull(create(p));
        p.setProperty("turn.urls","stun:stun.example:3478,turns:turn.example:443?transport=tcp");
        var service=create(p);
        UUID player=UUID.fromString("00000000-0000-0000-0000-000000000099");
        String grant=service.issue(player,1735689600L);
        assertFalse(grant.contains(p.getProperty("turn.secret")));
        assertFalse(grant.contains("tokenId"));
        var servers=decode(grant,service.urls);
        assertEquals(2,servers.size());
        assertFalse(servers.get(0).containsKey("credential"));
        assertEquals("1735693200:"+player,servers.get(1).get("username"));
        assertEquals("BFb+UHI5o5lawE+PGwVVEqQE5fc=",servers.get(1).get("credential"));
        assertTrue(decode(grant,List.of()).isEmpty());
        assertTrue(decode(grant,service.urls.subList(0,1)).isEmpty());
        assertTrue(decode("{}",service.urls).isEmpty());
    }

    @Test public void cloudReplyFilteredToKnownIceEndpoints() throws Exception {
        var json="""
                {"iceServers":[
                  {"urls":["stun:stun.cloudflare.com:3478","stun:unrelated.example"]},
                  {"urls":["turn:turn.cloudflare.com:443?transport=udp","turns:turn.cloudflare.com:443?transport=tcp"],
                   "username":"operator","credential":"temporary"}]}
                """;
        var grant=cloudReply(json);
        assertFalse(grant.contains("unrelated.example"));
        Properties props=new Properties();
        props.setProperty("turnTokenId","operator-key");
        props.setProperty("turnApiToken","test-temporary-token");
        var service=create(props);
        var list=decode(grant,service.urls);
        assertEquals(3,list.size());
        assertEquals("temporary",list.getLast().get("credential"));
        assertThrows(IOException.class,()->cloudReply("{\"iceServers\":[]}"));
    }

    @Test public void rejectTemplatesAndOtherProtocols() {
        assertEquals(List.of("stun:[::1]:3478","turns:relay.example:443?transport=tcp"),
                addresses("stun:[::1]:3478,turns:relay.example:443?transport=tcp,turn:host:70000,"+
                        "https://example.test,turn:host@other,turns:host?transport=udp,stun:invalid/path,turn:host:0"));
        assertNull(create(new Properties()));
    }
}
