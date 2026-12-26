package com.example.stagelink;

import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ScreeningTest {
    @Test public void simultaneousVideoSubscriptionsShareOneBoundedRefreshPerRoom() {
        var first = new Screening.Keyframes();
        var other = new Screening.Keyframes();
        long start = Long.MAX_VALUE - 42;
        assertTrue(first.request(start));
        for (int i=1; i<=100; i++) assertFalse(first.request(start+i*1_000_000L));
        assertTrue(other.request(start));
        assertFalse(first.request(start+599_999_999L));
        assertTrue(first.request(start+600_000_000L));
        assertFalse(first.request(start+600_000_000L));
    }

    @Test public void allRoomsFitTheExistingSignalLimitEvenAtNegativeCoordinates() {
        var screens = new HashSet<BlockPos>();
        var boxes = new HashSet<BlockPos>();
        for (int i=0;i<Screening.LIMIT;i++) {
            screens.add(new BlockPos(-29_000_000+i,-26,17));
            boxes.add(new BlockPos(-29_000_000+i,259,-29_000_000));
        }
        var patch = new Screening.Patch(new BlockPos(-1,4,-7),96,screens,boxes);
        var packet = new StageSignal(StageSignal.Kind.FILM_PATCH,UUID.randomUUID(),patch.encode());
        assertEquals(patch,Screening.Patch.read(packet.body()));
        boxes.add(new BlockPos(0,0,0));
        assertThrows(IllegalArgumentException.class,()->new Screening.Patch(new BlockPos(0,0,0),50,screens,boxes));
        assertEquals(Screening.LIMIT,patch.speakers().size());
        var empty = new Screening.Patch(new BlockPos(0,0,0),0,Set.of(),Set.of());
        assertEquals(empty,Screening.Patch.read(empty.encode()));
    }
    @Test public void invitationsAreBoundedAndCannotSelectUnknownPresets() {
        var n = new Screening.Notice(new BlockPos(-9,230,12),"QA_1",3,4,6);
        assertEquals(n,Screening.Notice.read(n.encode()));
        for (String body : List.of("0|a|1|1|0","0|a|1|9|8","0|a|0|0|3","0|a|5|0|8","0|player|two|1|0|2"))
            assertThrows(IllegalArgumentException.class,()->Screening.Notice.read(body));
        for (String value : List.of("-1","5","24","","11"," 2"))
            assertEquals(-1,Screening.quality(value));
        assertEquals(0,Screening.quality("0"));
        assertEquals(4,Screening.quality("4"));
        for (String body : List.of("0|-1||","1|101|1|2","1|3|1,|","https://example.org"))
            assertThrows(IllegalArgumentException.class,()->Screening.Patch.read(body));
    }

    @Test public void screeningDoesNotEnterVoiceOrFileTransferHandlers() {
        for (var k : StageSignal.Kind.values()) {
            assertEquals(k.name().startsWith("MIC_"),k.voice());
            assertEquals(k.name().startsWith("FILM_"),k.screening());
        }
    }
}
