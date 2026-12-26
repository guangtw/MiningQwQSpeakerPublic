package com.example.stagelink;

import org.junit.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

import static com.example.stagelink.StageSignal.Kind.*;
import static org.junit.Assert.*;

public class AssetStorageProviderTest {
    private final Asset key=new Asset("asset://"+"0".repeat(64)+".ogg");
    private final Instant time=Instant.parse("2025-01-01T00:00:00Z");
    private Properties config() {
        var p=new Properties();
        p.setProperty("s3.endpoint","https://objects.example.org/");
        p.setProperty("s3.bucket","test-bucket");
        p.setProperty("s3.accessKeyId","STAGETESTKEY");
        p.setProperty("s3.secretAccessKey","not-a-live-credential");
        return p;
    }
    @Test public void independentBotocoreS3QuerySignatures() {
        var s=AssetStorageProvider.create(config());
        var get=s.sign("GET",key,0,time).toASCIIString();
        var head=s.sign("HEAD",key,0,time).toASCIIString();
        var put=s.sign("PUT",key,50000,time).toASCIIString();
        assertTrue(get.endsWith("c102a2733bc77b311dc887ac35530c8ea964ac11f6ce0ecf82f77d00714ea95c"));
        assertTrue(head.endsWith("bba9c044aa8af1654d5c0fb999f5b622a9889f50f1496d26b466c102741bd8bb"));
        assertTrue(put.endsWith("fa63a2d43035bb6804a09b5a4853bece04da70432118a6df4250142cce574859"));
        assertNotEquals(put,s.sign("PUT",key,50001,time).toASCIIString());
        assertFalse(put.contains("not-a-live-credential"));
        assertTrue(put.contains("X-Amz-Expires=300"));
        assertThrows(IllegalArgumentException.class,()->s.sign("PUT",key,Asset.LIMIT+1,time));
        assertThrows(IllegalArgumentException.class,()->s.sign("DELETE",key,0,time));
    }

    @Test public void explicitCdnAndExactContentAddressOnly() throws Exception {
        var p=config();
        p.setProperty("s3.publicBaseUrl","https://cdn.example.org/music/");
        var s=AssetStorageProvider.create(p);
        var url=s.get(key).toASCIIString();
        assertEquals("https://cdn.example.org/music/assets/"+key.name(),url);
        assertEquals(s.get(key),AssetTransfers.bound(url,s.publicBase,key));
        for (String bad:List.of(url+"#a",url.replace("cdn.","wrong."),url.replace("ogg","mp3"),
                url.replace("/assets","//assets"),url.replace("cdn.","name@cdn.")))
            assertThrows(IOException.class,()->AssetTransfers.bound(bad,s.publicBase,key));
        p.setProperty("s3.maxObjectMb","129");
        assertNull(AssetStorageProvider.create(p));
        p.setProperty("s3.maxObjectMb","4");
        p.setProperty("s3.endpoint","http://example.org");
        assertNull(AssetStorageProvider.create(p));
    }

    @Test public void noSilentOptInOrProviderSwitch() {
        var sent=new ArrayList<StageSignal>();
        var client=new AssetTransfers(sent::add,t->{},(k,ok)->{});
        UUID id=UUID.randomUUID();
        client.receive(new StageSignal(LINK_INFO,id,"0||https://objects.example.org/bucket||8388608|0"));
        assertFalse(client.download(key));
        client.choose(2);
        assertEquals(0,client.mode());
        client.choose(1);
        assertTrue(client.download(key));
        assertEquals(1,sent.size());
        assertEquals(STORE_GET,sent.getFirst().kind());
        client.receive(new StageSignal(LINK_INFO,id,"0||https://other.example.org/bucket||8388608|1"));
        assertEquals(0,client.mode());
        assertFalse(client.download(key));
        assertEquals(-1,client.ticket());
        client.choose(2);
        var ticket=client.ticket();
        client.choose(0);
        client.choose(2);
        assertNotEquals(ticket,client.ticket());
    }
}
