package com.example.network;

import com.example.audio.StageEnvelope;
import com.example.block.LightCue;
import com.example.block.StageScenes;
import com.example.client.StageColors;
import com.example.screen.ScreenDisplayMode;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.Test;

import java.util.*;

import static com.example.block.LightCue.Edit.*;
import static org.junit.Assert.*;

public class StageShowTest {
    private static byte[] stereo(int hz) {
        byte[] data=new byte[4800*4];
        for(int i=0;i<4800;i++) {
            int a=(int)(4900*Math.sin(2*Math.PI*i*hz/48000));
            data[4*i]=(byte)a;
            data[4*i+1]=(byte)(a>>8);
            data[4*i+2]=(byte)-a;
            data[4*i+3]=(byte)(-a>>8);
        }
        return data;
    }

    @Test public void independentStereoBandsNeverModifyTheMaster() {
        int band=0;
        for(int hz:new int[]{60,900,8000}) {
            band++;
            var data=stereo(hz);
            var before=data.clone();
            var meter=new StageEnvelope(-982);
            try {
                meter.feed(data,4800,48000);
                float level=StageEnvelope.read(-982,band);
                for(int i=1;i<=3;i++) if(i!=band) assertTrue(hz+" Hz leaked to "+i,level>StageEnvelope.read(-982,i)+.3f);
                assertArrayEquals(before,data);
            } finally { meter.close(); }
        }
    }

    @Test public void beatAdvancesOncePerAttack() {
        var meter=new StageEnvelope(-983);
        try {
            for(int n=1;n<=3;n++) {
                meter.feed(stereo(60),4800,48000);
                meter.feed(stereo(60),4800,48000);
                assertEquals(n,StageEnvelope.beats(-983));
                for(int j=0;j<3;j++) meter.feed(stereo(0),4800,48000);
            }
        } finally {meter.close();}
        assertEquals(0,StageEnvelope.beats(-983));
    }

    @Test public void palettePrefersDistinctColors() {
        assertNull(StageColors.extract(i->0xffaaaaaa));
        var pair=StageColors.extract(i->i<180 ? 0xffff0000 : 0xff0000ff);
        assertEquals(0xf60000,pair.main());
        assertEquals(0x0000f6,pair.accent());
    }

    @Test public void chaseSkipsNonParticipantsWithoutLosingManualOrder() {
        var base=LightCue.DEFAULT.edit(BAND,4);
        var a=new StageRigPacket.Lamp(new BlockPos(0,68,1),true,Direction.NORTH,base.ordered(300,228,3));
        var b=new StageRigPacket.Lamp(new BlockPos(1,68,1),true,Direction.NORTH,base.edit(MUSIC,0).ordered(200,228,3));
        var c=new StageRigPacket.Lamp(new BlockPos(2,68,1),true,Direction.NORTH,base.ordered(100,228,3));
        var order=LightOrder.arrange(List.of(a,b,c),new LampEditPacket(a.pos(),Set.of(b.pos()),MUSIC,0));
        assertEquals(c.pos(),order.getFirst().pos());
        assertEquals(2,order.getFirst().cue().count());
        assertEquals(0,order.getFirst().cue().beatIndex());
        assertFalse(order.get(1).cue().chasing());
        assertEquals(1,order.getLast().cue().beatIndex());
    }

    @Test public void sceneAndBlackoutPreserveEveryCueField() {
        int aim=LightCue.focus(-48,-3,48,true);
        var program=LightCue.DEFAULT.edit(AIM,aim).edit(TEMPO,120).edit(PALETTE,2).edit(BAND,4)
                .beatPosition(511,512).edit(STEP,14).ordered(511,228,3);
        assertEquals(2,program.cycle(),0);
        assertEquals(511,program.beatIndex());
        assertEquals(512,program.count());
        assertEquals(aim,program.aim());
        assertEquals(0,program.edit(TILT,15).aim());
        assertEquals(0,program.edit(PERIOD,10).bpm());
        for(boolean lit:new boolean[]{true,false}) {
            var dark=program.blackout(true,lit).blackout(true,false);
            assertEquals(lit,dark.restoreLit());
            assertEquals(program,dark.blackout(false,false));
        }
        var scene=new StageScenes();
        var lamp=new StageRigPacket.Lamp(new BlockPos(-5,63,2),true,Direction.EAST,program,40);
        assertTrue(scene.store(3,ScreenDisplayMode.CONCERT,true,"","",75,List.of(lamp)));
        var tags=new HashMap<String,String>();
        scene.write(tags::put);
        var copy=new StageScenes();
        copy.load(tags::get);
        assertEquals(8,copy.mask());
        assertEquals(75,copy.recall(3).volume());
        assertEquals(lamp,copy.recall(3).fixtures().get(lamp.pos()));
        copy.clear(3);
        assertEquals(0,copy.mask());
        copy.load(key->"invalid");
        assertNull(copy.recall(0));
    }
}
