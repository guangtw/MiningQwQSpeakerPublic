package com.example.stagelink;

import java.nio.file.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AssetChecksTest {
    private final Queue<Runnable> io=new ArrayDeque<>(), client=new ArrayDeque<>();
    private final List<AssetChecks.Result> results=new ArrayList<>();
    private final AssetChecks checks=new AssetChecks(key->{},io::add,client::add,results::add);
    private static Asset key(int i) { return new Asset("asset://%064x.wav".formatted(i)); }

    private void deliver() {
        io.remove().run();
        client.remove().run();
    }

    @Test public void demandAndQueriesShareWorkAndClosedOffersStayClosed() {
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        checks.query(key(1),first);
        checks.request(key(1));
        checks.request(key(1));
        checks.query(key(1),second);
        checks.query(key(1),second);
        assertEquals(1,io.size());
        io.remove().run();
        assertTrue(results.isEmpty());
        checks.close(first);
        client.remove().run();
        assertEquals(List.of(new AssetChecks.Result(key(1),AssetChecks.State.VERIFIED,true,List.of(second))),results);
    }

    @Test public void revokingConsentInvalidatesAnAlreadyQueuedReplyEvenAfterRejoin() {
        checks.request(key(1));
        checks.query(key(1),UUID.randomUUID());
        io.remove().run();
        checks.clear();
        checks.request(key(1));
        client.remove().run();
        assertTrue(results.isEmpty());
        deliver();
        assertEquals(List.of(new AssetChecks.Result(key(1),AssetChecks.State.VERIFIED,true,List.of())),results);
    }

    @Test public void closeAndRejoinCannotStartUnboundedWorkers() {
        for (int i=1;i<=4;i++) checks.request(key(i));
        for (int i=5;i<100;i++) {
            checks.clear();
            checks.request(key(i));
        }
        assertEquals(4,io.size());
        for (int i=0;i<4;i++) deliver();
        assertTrue(results.isEmpty());
        deliver();
        assertEquals(key(99),results.getFirst().key());
        assertTrue(io.isEmpty());
    }

    @Test public void currentAndQueuedTracksKeepSpaceDuringManySimultaneousQueries() {
        for (int i=0;i<256;i++) checks.query(key(i),UUID.randomUUID());
        for (int i=256;i<288;i++) checks.request(key(i));
        assertEquals(4,io.size());
        while (!io.isEmpty()) {
            assertTrue(io.size()<=4);
            deliver();
        }
        assertEquals(64,results.size());
        assertEquals(32,results.stream().filter(AssetChecks.Result::wanted).count());
        assertEquals(key(287),results.getLast().key());
    }

    @Test public void onlyAnAbsentOrEvictedEntryTriggersANewDownload() {
        var check=new AssetChecks(key->{
            if (key.equals(key(1))) throw new NoSuchFileException("absent");
            if (key.equals(key(2))) throw new Asset.InvalidContent("bad header");
            if (key.equals(key(3))) throw new AccessDeniedException("private");
            if (key.equals(key(4))) throw new SecurityException();
        },io::add,client::add,results::add);
        for (int i=1;i<=5;i++) check.request(key(i));
        while (!io.isEmpty()) deliver();
        assertEquals(List.of(AssetChecks.State.MISSING,AssetChecks.State.MISSING,AssetChecks.State.UNREADABLE,
                AssetChecks.State.UNREADABLE,AssetChecks.State.VERIFIED),
                results.stream().map(AssetChecks.Result::state).toList());
    }
}
