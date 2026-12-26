package com.example.stagelink;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.Assert.*;
import static com.example.stagelink.StageSetup.Slot.*;

public class StageSetupTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void changingOneProviderPreservesCommentsManualSettingsAndContinuedProperties() throws Exception {
        String head="# 已有设置\r\n! private\r\nturn.urls=turns:edge.example.org:443?transport=tcp\r\n"
                +"turn.secret=abc\\\r\n  1234567890abcdef\r\nassetRelayHourlyMb: 123\r\n";
        String before=head+"relay.password=old-key\nrelay.baseUrl=https://old.example.org\nrelay.user=test\n";
        String text=StageSetup.merged(before,RELAY,Map.of("relay.baseUrl","https://host.example.org",
                "relay.bearer","test_TOKEN.01==","relay.capacity","75"));
        assertTrue(text.startsWith(head));
        assertFalse(text.contains("old-key"));
        Properties p=new Properties();
        p.load(new StringReader(text));
        assertNotNull(BroadcastRelayProvider.create(p));
        assertNotNull(IceServerProvider.create(p));
        assertEquals("test_TOKEN.01==",p.getProperty("relay.bearer"));
        assertEquals(head,StageSetup.merged(text,RELAY,Map.of()));
    }

    @Test public void neverPatchAnUnexpectedKeyOrAllowAFieldToInjectASecondProvider() {
        assertThrows(IllegalArgumentException.class,()->StageSetup.merged("",RELAY,
                Map.of("s3.secretAccessKey","secret")));
        assertThrows(IllegalArgumentException.class,()->StageSetup.merged("",ICE,
                Map.of("turn.urls","turn:host.example.org","turn.secret","long_secret_for_testing\nadmin=on")));
        assertThrows(IllegalArgumentException.class,()->StageSetup.merged("",STORAGE,
                Map.of("s3.endpoint","http://public.example.org","s3.bucket","test",
                        "s3.accessKeyId","TEST","s3.secretAccessKey","test")));
        assertThrows(IllegalArgumentException.class,()->StageSetup.merged("",ICE,
                Map.of("turn.urls","stun:host.example.org","turn.secret","long_secret_for_testing")));
    }

    @Test public void fileUpdateIsAtomicAndAbortsOnAnExternalEdit() throws Exception {
        var dir=tmp.newFolder("config").toPath();
        var file=dir.resolve("stagelink-server.properties");
        String body=StageSetup.merged("",ICE,Map.of("turn.urls","turns:studio.example.org:443?transport=tcp",
                "turn.secret","temporary-only-123"));
        StageSetup.persist(file,"",body);
        assertEquals(body,StageSetup.load(file));
        Files.writeString(file,"# manual edit\n");
        assertThrows(IOException.class,()->StageSetup.persist(file,body,""));
        assertEquals("# manual edit\n",Files.readString(file));
        try (var files=Files.list(dir)) { assertEquals(1,files.count()); }
    }

    @Test public void clientsCannotEnableAnOperatorProbeByChoosingCloudDownloads() {
        List<StageSignal> sent=new ArrayList<>();
        var net=new StageNetwork(sent::add);
        var id=UUID.randomUUID();
        net.receive(new StageSignal(StageSignal.Kind.LINK_INFO,id,"0|||||0|0|0|0|0"));
        net.testStorage();
        assertTrue(sent.isEmpty());
        net.receive(new StageSignal(StageSignal.Kind.LINK_INFO,id,"0|||||0|0|0|0|1"));
        net.testStorage();
        net.testStorage();
        assertEquals(1,sent.size());
        assertEquals("storage",sent.getFirst().body());
        net.receive(new StageSignal(StageSignal.Kind.LINK_TEST,id,"ok"));
        assertTrue(net.testingStorage());
        net.receive(new StageSignal(StageSignal.Kind.LINK_TEST,sent.getFirst().session(),"cleanup"));
        assertTrue(net.storageResult().contains("删除"));
        assertFalse(net.testingStorage());
    }
}
