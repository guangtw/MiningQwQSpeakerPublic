package com.example.stagelink;

import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ScreeningTest {
    @Test public void slowRejoinAdvancesOneRefreshAndPreservesThePostHandshakeFallback() {
        var schedule=new Screening.Refresh();
        long start=Long.MAX_VALUE-70_000_000L;
        assertFalse(schedule.lead(0, start));
        assertFalse(schedule.lead(start, start+99_999_999L));
        long sent=start+100_000_000L;
        assertTrue(schedule.lead(start,sent));
        assertFalse(schedule.lead(start,sent+1));
        assertFalse(schedule.take(sent+2,true));
        assertFalse(schedule.take(sent+599_999_999L,false));
        assertTrue(schedule.take(sent+600_000_000L,false));
        assertFalse(schedule.take(sent+1_200_000_000L,false));
        assertTrue(schedule.take(sent+1_200_000_000L,true));
        assertFalse(schedule.take(sent+5_000_000_000L,true));
        schedule.reset();
        assertTrue(schedule.take(sent,true));
        assertFalse(schedule.take(sent+2,true));
        schedule.reset();
        assertFalse(schedule.take(sent+5_000_000_000L,false));
    }

    @Test public void absentVideoGetsOneRetryWhileTheSeatRemainsActive() {
        var wait=new Screening.VideoWait();
        long t=Long.MAX_VALUE-73,interval=Screening.VideoWait.TIMEOUT_NS;
        assertFalse(wait.retry(t,true,false));
        assertFalse(wait.retry(t+interval-1,true,false));
        assertTrue(wait.retry(t+interval,true,false));
        assertFalse(wait.failed());
        assertFalse(wait.retry(t+interval*2,true,false));
        assertTrue(wait.failed());
        for (int i=3;i<100;i++) assertFalse(wait.retry(t+interval*i,true,false));
        assertFalse(wait.retry(t+interval*101,true,true));
        assertFalse(wait.failed());
    }

    @Test public void anOutCueSuspendsTheDeadlineWithoutCreatingAnotherRetryBudget() {
        var wait=new Screening.VideoWait();
        long step=Screening.VideoWait.TIMEOUT_NS;
        assertFalse(wait.retry(0,false,false));
        assertFalse(wait.retry(10*step,true,false));
        assertTrue(wait.retry(11*step,true,false));
        assertFalse(wait.retry(12*step,false,false));
        assertFalse(wait.retry(40*step,true,false));
        assertFalse(wait.failed());
        assertFalse(wait.retry(41*step,true,false));
        assertTrue(wait.failed());
        wait.reset();
        assertFalse(wait.failed());
        assertFalse(wait.retry(42*step,true,false));
        assertTrue(wait.retry(43*step,true,false));
    }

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

    @Test public void staleOrChangedInvitationCannotGrantFutureConsent() {
        var desk=new BlockPos(1,3,5);
        var invitation=new Screening.Notice(desk,"HostA",2,2,8);
        var changed=new Screening.Notice(desk,"HostB",2,2,8);
        var id=UUID.randomUUID();
        var packets=new ArrayList<StageSignal>();
        var client=new ScreeningClient(packets::add);
        client.answer(id,invitation,2,true);
        client.receive(new StageSignal(StageSignal.Kind.FILM_INVITE,id,changed.encode()));
        client.answer(id,invitation,2,true);
        client.answer(id,changed,4,true);
        assertEquals(-1,client.preferredQuality(invitation));
        assertEquals(-1,client.preferredQuality(changed));
        assertTrue(packets.isEmpty());
        assertFalse(invitation.sameOffer(new Screening.Notice(desk,"HostA",2,2,8,false)));
        assertFalse(invitation.sameOffer(new Screening.Notice(desk,"HostA",2,2,50)));
    }

    @Test public void aRouteChangeDuringJoinNeedsFreshConsent() {
        var desk = new BlockPos(1,3,5);
        var direct = new Screening.Notice(desk,"Host",2,0,8);
        var audience = new Screening.Notice(desk,"Host",2,1,8);
        var relay = new Screening.Notice(desk,"Host",2,1,50);
        var id = UUID.randomUUID();
        var packets = new ArrayList<StageSignal>();
        var client = new ScreeningClient(packets::add);
        client.receive(new StageSignal(StageSignal.Kind.FILM_INVITE,id,direct.encode()));
        client.answer(id,direct,2,true);
        client.receive(new StageSignal(StageSignal.Kind.FILM_INVITE,id,audience.encode()));
        assertTrue(client.watching());
        client.receive(new StageSignal(StageSignal.Kind.FILM_INVITE,id,relay.encode()));
        assertFalse(client.watching());
        client.answer(id,direct,2,true);
        assertEquals(-1,client.preferredQuality(direct));
        assertEquals(-1,client.preferredQuality(relay));
        assertEquals(1,packets.size());
        client.answer(id,relay,0,false);
        assertTrue(client.audioOnly());
    }

    @Test public void switchingSeatsPreservesOnlyTheNewExplicitOptIn() {
        var desk=new BlockPos(1,3,5);
        var first=new Screening.Notice(desk,"Host",3,0,8);
        var updated=new Screening.Notice(desk,"Host",3,2,8);
        var id=UUID.randomUUID();
        var packets=new ArrayList<StageSignal>();
        var client=new ScreeningClient(packets::add);
        client.receive(new StageSignal(StageSignal.Kind.FILM_INVITE,id,updated.encode()));
        client.answer(id,first,2,true);
        assertEquals(2,client.preferredQuality(updated));
        assertEquals(-1,client.preferredQuality(new Screening.Notice(desk,"Host",2,0,50)));
        client.answer(id,updated,0,true);
        assertEquals(0,client.preferredQuality(updated));
        assertEquals(-1,client.preferredQuality(new Screening.Notice(desk,"Host",2,0,8,false)));
        assertEquals(List.of("2","0"),packets.stream().map(StageSignal::body).toList());
        client.leave();
        assertEquals(-1,client.preferredQuality(updated));
        client.answer(id,updated,2,false);
        assertEquals(-1,client.preferredQuality(first));
    }

    @Test public void screeningDoesNotEnterVoiceOrFileTransferHandlers() {
        for (var k : StageSignal.Kind.values()) {
            assertEquals(k.name().startsWith("MIC_"),k.voice());
            assertEquals(k.name().startsWith("FILM_"),k.screening());
        }
    }
}
