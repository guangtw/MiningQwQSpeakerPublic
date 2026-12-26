package com.example.network;

import com.example.block.LightCue;
import com.example.block.StageScenes;
import com.example.screen.ScreenDisplayMode;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.*;

public class MediaPublicationTest {
    private static final String STABLE="https://stage.example/camera";
    private static final String PRIVATE="https://stage.example/cue.flac?X-Amz-Signature=fixture";
    private static final BlockPos POS=new BlockPos(18,65,-30);

    @Test public void explicitCommandsFailBeforeWritingAnythingAndAnIntentionalClearStillWorks() {
        var buf=new PacketByteBuf(Unpooled.buffer());
        try {
            assertThrows(IllegalArgumentException.class,()->new SetWebScreenUrlPacket(POS,PRIVATE).write(buf));
            assertThrows(IllegalArgumentException.class,()->new ConsoleControlPacket(
                    POS,ConsoleControlPacket.Action.PUSH_STAGE,STABLE,PRIVATE).write(buf));
            assertEquals(0,buf.writerIndex());
            new SetWebScreenUrlPacket(POS,"").write(buf);
            assertEquals("",SetWebScreenUrlPacket.read(buf).url());
            new ConsoleControlPacket(POS,ConsoleControlPacket.Action.PUSH_STAGE,STABLE,"").write(buf);
            assertEquals(STABLE,ConsoleControlPacket.read(buf).songId());
        } finally {buf.release();}
    }

    @Test public void automaticPacketsNeverSerializeAGrantInEitherDirection() {
        assertEquals("",new StageArtPacket(POS,PRIVATE).url());
        assertEquals("",new AudioStatePacket(POS,"netease",PRIVATE,100,120,20,45,AudioStatePacket.State.PLAYING).sourceUrl());
        var rig=new StageRigPacket(POS,"Test",1,1,false,ScreenDisplayMode.CONCERT,false,STABLE,PRIVATE,
                List.of(),false,false,100,1000,70,List.of(),List.of());
        assertEquals(STABLE,rig.url());
        assertEquals("",rig.audio());
        var buf=new PacketByteBuf(Unpooled.buffer());
        try {
            new ScreenMediaDiscoveredPacket(POS,PRIVATE).write(buf);
            new StagePlaybackReportPacket(POS,PRIVATE,true,1).write(buf);
            new StagePlaybackSyncPacket(POS,PRIVATE,true,1,100L).write(buf);
            new ImportNeteasePlaylistPacket(POS,"https://music.163.com/playlist?token=fixture").write(buf);
            assertEquals("",ScreenMediaDiscoveredPacket.read(buf).discoveredUrl());
            assertEquals("",StagePlaybackReportPacket.read(buf).url());
            assertEquals("",StagePlaybackSyncPacket.read(buf).url());
            assertEquals("",ImportNeteasePlaylistPacket.read(buf).neteaseShareUrl());
            assertEquals(0,buf.readableBytes());
            assertTrue(ImportNeteasePlaylistPacket.allowed("https://music.163.com/#/playlist?id=321"));
            assertFalse(ImportNeteasePlaylistPacket.allowed("https://notmusic.163.com/playlist?id=321"));
        } finally {buf.release();}
    }

    @Test public void oldSceneKeepsFixturesVolumeAndPublicPageWhileRemovingJustTheGrant() throws IOException {
        var raw=new ByteArrayOutputStream();
        var cue=LightCue.DEFAULT.blackout(true,true);
        try (var out=new DataOutputStream(raw)) {
            out.writeByte(1);
            out.writeUTF(ScreenDisplayMode.CONCERT.name());
            out.writeBoolean(false);
            out.writeUTF(STABLE);
            out.writeUTF(PRIVATE);
            out.writeByte(81);
            out.writeShort(1);
            out.writeLong(POS.asLong());
            out.writeBoolean(true);
            out.writeByte(Direction.EAST.ordinal());
            out.writeByte(40);
            out.writeLong(cue.pack());
            out.writeShort(cue.sequence());
            out.writeLong(cue.show());
        }
        String encoded=Base64.getEncoder().encodeToString(raw.toByteArray());
        var scenes=new StageScenes();
        scenes.load(key->"ShowLook2".equals(key)?encoded:"invalid");
        assertEquals(4,scenes.mask());
        var look=scenes.recall(2);
        assertEquals(STABLE,look.page());
        assertEquals("",look.audio());
        assertEquals(81,look.volume());
        assertEquals(new StageRigPacket.Lamp(POS,true,Direction.EAST,cue,40),look.fixtures().get(POS));
        assertTrue(scenes.store(1,ScreenDisplayMode.CINEMA,false,PRIVATE,PRIVATE,70,List.of()));
        var tags=new HashMap<String,String>();
        scenes.write(tags::put);
        for (String value:tags.values())
            assertFalse(new String(Base64.getDecoder().decode(value),StandardCharsets.ISO_8859_1).contains("fixture"));
        var copy=new StageScenes();
        copy.load(tags::get);
        assertEquals(look,copy.recall(2));
        assertEquals("",copy.recall(1).page());
        var again=new HashMap<String,String>();
        copy.write(again::put);
        assertEquals(tags,again);
    }
}
