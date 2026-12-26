package com.example.network;

import com.example.audio.StageEnvelope;
import com.example.audio.queue.ConsolePlaybackQueue;
import com.example.block.LightCue;
import com.example.network.StageRigPacket.Lamp;
import com.example.screen.console.ConfirmActionGuard;
import com.example.screen.console.ConsoleSongFilter;
import com.example.data.WorldSong;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class StageDeskTest {
    private static final BlockPos POS=new BlockPos(2,63,4);

    private Lamp lamp(int x,int group) {
        return new Lamp(new BlockPos(x,66,1),true,Direction.NORTH,LightCue.DEFAULT.edit(LightCue.Edit.GROUP,group));
    }

    @Test public void sequenceSurvivesEmptyGroupsAndManualMoves() {
        var a=lamp(-3,1);
        var b=lamp(2,1);
        var c=lamp(0,1);
        var d=lamp(3,2);
        var all=List.of(a,b,c,d);
        var targets=new LinkedHashSet<>(List.of(b.pos(),a.pos(),c.pos()));
        var request=new LampEditPacket(POS,targets,LightCue.Edit.ORDER,3);
        var buf=new PacketByteBuf(Unpooled.buffer());
        request.write(buf);
        var decoded=LampEditPacket.read(buf);
        var manual=LightOrder.arrange(all,decoded);
        assertEquals(List.of(b.pos(),a.pos(),c.pos()),LightOrder.members(manual,1).stream().map(Lamp::pos).toList());
        var groups=List.of(4,2,3,1);
        var ordered=LightOrder.arrange(manual,new LampEditPacket(POS,targets,LightCue.Edit.GROUP_ORDER,LightOrder.encode(groups)));
        assertEquals(groups,LightOrder.groups(ordered));
        assertEquals(List.of(d.pos(),b.pos(),a.pos(),c.pos()),ordered.stream().map(Lamp::pos).toList());
        assertEquals(4,ordered.stream().map(l->l.cue().rank()).distinct().count());
        var smart=LightOrder.arrange(ordered,new LampEditPacket(POS,targets,LightCue.Edit.ORDER,4));
        assertEquals(List.of(a.pos(),c.pos(),b.pos()),LightOrder.members(smart,1).stream().map(Lamp::pos).toList());
        for (var l:smart) assertEquals(l.cue(),LightCue.unpack(l.cue().pack(),l.cue().sequence()));
    }

    @Test public void groupOrderingUsesBothAxesAndPreservesEmptySlots() {
        assertEquals(List.of(2,1,3,4),LightOrder.automaticGroups(List.of(lamp(10,1),lamp(1,2))));
        var behind=new Lamp(new BlockPos(0,66,14),true,Direction.NORTH,LightCue.DEFAULT.edit(LightCue.Edit.GROUP,1));
        assertEquals(List.of(2,1,3,4),LightOrder.automaticGroups(List.of(behind,lamp(1,2))));
    }

    @Test public void fourStepProgramIsStableAcrossSaveAndLoopsSmoothly() {
        var cue=LightCue.DEFAULT.edit(LightCue.Edit.MOTION,2)
                .edit(LightCue.Edit.STEP,1).edit(LightCue.Edit.STEP,14).edit(LightCue.Edit.STEP,18);
        assertArrayEquals(new int[]{1,2,4,3},new int[]{cue.step(0),cue.step(1),cue.step(2),cue.step(3)});
        assertEquals(cue,LightCue.unpack(cue.pack(),cue.sequence()));
        assertEquals(cue.frame(3,0).gain(),cue.frame(27,0).gain(),.001);
        assertEquals(cue.frame(23.999,0).pan(),cue.frame(24,0).pan(),.05);
        assertEquals(0,cue.edit(LightCue.Edit.MOTION,0).sequence());
    }

    @Test public void boundedBrightnessAndMusicEnvelopeAreIndependentOfColour() {
        var cue=LightCue.DEFAULT.edit(LightCue.Edit.COLOR,0x9030ff).edit(LightCue.Edit.LEVEL,63)
                .edit(LightCue.Edit.MUSIC,1).edit(LightCue.Edit.MOTION,2).ordered(511,228,4);
        assertEquals(cue,LightCue.unpack(cue.pack(),cue.sequence()));
        assertEquals(.63,cue.frame(0,1).gain(),.001);
        assertEquals(26,cue.frame(1.5,1).pan(),.01);
        assertTrue(cue.frame(0,0).gain()<.2);
        assertEquals(0,cue.edit(LightCue.Edit.LEVEL,-15).frame(0,1).gain(),0);
        var meter=new StageEnvelope(356);
        byte[] audio=new byte[4096];
        meter.feed(audio,1024,48000);
        assertEquals(0,StageEnvelope.read(356),0);
        for(int i=0;i<1024;i++) {
            short v=(short)(13000*Math.sin(2*Math.PI*80*i/48000));
            audio[4*i]=audio[4*i+2]=(byte)v;
            audio[4*i+1]=audio[4*i+3]=(byte)(v>>8);
        }
        var original=audio.clone();
        meter.feed(audio,1024,48000);
        assertArrayEquals(original,audio);
        assertTrue(StageEnvelope.read(356)>.7);
        meter.close();
        assertEquals(0,StageEnvelope.read(356),0);
    }

    @Test public void queueJumpDoesNotCollapseDuplicatesAndBatchDoesNotShiftPlayback() {
        var q=new ConsolePlaybackQueue(123);
        q.replaceContext(List.of("a","c","a","b","x"),0);
        long id=q.entries().get(2).entryId();
        assertNull(q.jump(id,q.revision()-1));
        assertEquals(id,q.jump(id,q.revision()).entryId());
        q.removeSongs(Set.of("c","x"));
        assertEquals(id,q.current().entryId());
        assertEquals(1,q.currentIndex());
        assertEquals(List.of("a","a","b"),q.songIds());
    }

    @Test public void libraryBatchFitsSinglePayloadEvenWithLongMetadata() {
        var indexes=java.util.stream.IntStream.range(0,4096).boxed().toList();
        var request=new ConsoleQueueCommandPacket(POS,ConsoleQueueCommandPacket.Action.PLAY_LIBRARY,
                3,0,3050,"",null,List.of(),indexes);
        var buf=new PacketByteBuf(Unpooled.buffer());
        request.write(buf);
        assertTrue(buf.readableBytes()<32768);
        assertEquals(request,ConsoleQueueCommandPacket.read(buf));
    }

    @Test public void pinyinAndEmptySearch() {
        var filter=new ConsoleSongFilter();
        var song=new WorldSong("s","星光","乐队","","",0,"");
        assertEquals(List.of(song),filter.filter(List.of(song),"xg"));
        assertTrue(filter.filter(List.of(song),"qwertyyuuu").isEmpty());
    }

    @Test public void confirmationExpiresAndCannotTransferAcrossActions() {
        var guard=new ConfirmActionGuard();
        assertFalse(guard.confirm("clear",1));
        assertFalse(guard.confirm("delete",50));
        assertFalse(guard.confirm("delete",3050));
        assertTrue(guard.confirm("delete",3100));
        assertFalse(guard.pending("delete",3200));
    }
}
