package com.example.network;

import com.example.audio.StageEnvelope;
import com.example.block.LightCue;
import com.example.data.WorldMusicLibraryState;
import com.example.data.WorldPlaylist;
import com.example.data.WorldSong;
import com.example.network.StageRigPacket.Lamp;
import com.example.screen.ScreenDisplayMode;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class StageControlsTest {
    private static final BlockPos DESK=new BlockPos(1,64,2);

    @Test public void stageCodecIncludesLandmarksTransportAndTilt() {
        var lamp=new Lamp(new BlockPos(2,70,1),true,Direction.NORTH,LightCue.DEFAULT,40);
        var rig=new StageRigPacket(DESK,"Live",1,1,false,ScreenDisplayMode.CINEMA,false,"","",
                List.of(lamp),false,true,4000,123000,67,List.of(DESK.up()),List.of(DESK.down()));
        var buf=new PacketByteBuf(Unpooled.buffer());
        StageRigPacket.CODEC.encode(buf,rig);
        assertEquals(rig,StageRigPacket.CODEC.decode(buf));
        var push=new ConsoleControlPacket(DESK,ConsoleControlPacket.Action.PUSH_STAGE,
                "https://example.com/"+"a".repeat(400),"https://example.com/test.mp3");
        ConsoleControlPacket.CODEC.encode(buf,push);
        assertEquals(push,ConsoleControlPacket.CODEC.decode(buf));
        var mode=new SetWebScreenUrlPacket(DESK,"",true);
        mode.write(buf);
        assertEquals(mode,SetWebScreenUrlPacket.read(buf));
        assertEquals(0,buf.readableBytes());
        buf.release();
    }

    @Test public void playlistRemovalIsScopedEvenForTheLastTrack() {
        var state=new WorldMusicLibraryState();
        var song=new WorldSong("1","Song","Artist","Album","https://example.com/a.mp3",5000L,"");
        state.upsertCatalogSong(song);
        state.addToLibrary("1");
        state.setFavorite("1",true);
        for(String id:List.of("a","b")) state.putPlaylist(new WorldPlaylist(id,id,"local",List.of("1","1"),""));
        assertTrue(state.removeFromPlaylist("a",Set.of("1")));
        assertFalse(state.removeFromPlaylist("a",Set.of("1")));
        assertTrue(state.getPlaylist("a").trackSongIds().isEmpty());
        assertEquals(List.of("1","1"),state.getPlaylist("b").trackSongIds());
        assertTrue(state.isFavorite("1") && state.isInLibrary("1"));
        assertNotNull(state.getSong("1"));
    }

    @Test public void automaticSplitIgnoresScanOrderAndRetainsTheFourSteps() {
        var lamps=List.of(8,1,5,2).stream().map(x->new Lamp(new BlockPos(x,68,2),
                false,Direction.SOUTH,LightCue.DEFAULT,60)).toList();
        var targets=lamps.stream().map(Lamp::pos).collect(java.util.stream.Collectors.toSet());
        var result=LightOrder.preset(lamps,new LampEditPacket(DESK,targets,LightCue.Edit.PRESET,2<<24));
        assertEquals(List.of(1,2,5,8),result.stream().map(l->l.pos().getX()).toList());
        assertEquals(List.of(1,1,2,2),result.stream().map(l->l.cue().group()).toList());
        assertTrue(result.stream().allMatch(l->l.lit() && l.pitch()==60 && l.cue().motion()==4));
        var loop=LightCue.DEFAULT.edit(LightCue.Edit.STEP,9).edit(LightCue.Edit.STEP,12);
        var single=loop.edit(LightCue.Edit.MOTION,3);
        assertEquals(0,single.sequence());
        assertEquals(loop.sequence(),single.loop(loop.sequence()).sequence());
    }

    @Test public void webMeterStaysWithItsVenueAndClearsOnStop() {
        var meter=new StageEnvelope(-44);
        try {
            byte[] pcm=new byte[4096];
            java.util.Arrays.fill(pcm,(byte)90);
            meter.feed(pcm,1024,48000);
            StageEnvelope.routeWeb(42L,-44L);
            assertTrue(StageEnvelope.read(42)>0);
            assertEquals(0,StageEnvelope.read(43),0);
            StageEnvelope.routeWeb(43L,-44L);
            assertEquals(0,StageEnvelope.read(42),0);
            assertTrue(StageEnvelope.read(43)>0);
        } finally {
            StageEnvelope.routeWeb(null,null);
            meter.close();
        }
        assertEquals(0,StageEnvelope.read(43),0);
    }
}
