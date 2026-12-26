package com.example.stagelink;

import org.junit.Test;
import java.util.Properties;
import java.util.UUID;
import static org.junit.Assert.*;

public class RelayBudgetTest {
    private static final long MINUTE=60_000_000_000L;

    @Test public void noBytesWithoutExplicitOperatorBudgetAndSwitch() {
        Properties p=new Properties();
        assertFalse(new RelayBudget(p,true).frame(80,0));
        assertFalse(new RelayBudget(p,false).song(256,0));
        p.setProperty("allowInBandVoiceRelay","true");
        p.setProperty("assetRelayHourlyMb","100");
        assertFalse(new RelayBudget(p,true).frame(80,0));
        assertFalse(new RelayBudget(p,false).song(256,0));
        p.setProperty("voiceRelayHourlyMb","-1");
        p.setProperty("allowInBandAssetRelay","true");
        p.setProperty("assetRelayMaxSongMb","9");
        assertFalse(new RelayBudget(p,true).frame(80,0));
        assertFalse(new RelayBudget(p,false).song(256,0));
        p.setProperty("assetRelayMaxSongMb","8");
        p.setProperty("assetRelayHourlyMb","5000000000");
        assertFalse(new RelayBudget(p,false).song(256,0));
    }

    @Test public void reserveWholeFileBothDirectionsBeforeFirstByte() {
        Properties p=new Properties();
        p.setProperty("assetRelayHourlyMb","20");
        p.setProperty("allowInBandAssetRelay","true");
        RelayBudget b=new RelayBudget(p,false);
        assertFalse(b.song((8L<<20)+1,0));
        assertFalse(b.song(Long.MAX_VALUE,0));
        assertFalse(b.song(-1,0));
        assertEquals(20L<<20,b.available(0));
        assertTrue(b.song(8L<<20,1));
        long left=b.available(2);
        assertTrue(left<4L<<20);
        assertFalse(b.song(2L<<20,3));
        assertEquals(left,b.available(4));
        assertFalse(b.song(2L<<20,MINUTE*60));
        assertTrue(b.song(2L<<20,MINUTE*61));
        assertEquals(20L<<20,b.available(MINUTE*125));
    }

    @Test public void voiceHasItsOwnSlidingLimitWithNoBoundaryBurst() {
        Properties p=new Properties();
        p.setProperty("allowInBandVoiceRelay","true");
        p.setProperty("voiceRelayHourlyMb","1");
        RelayBudget b=new RelayBudget(p,true);
        assertFalse(b.frame(257,0));
        assertFalse(b.frame(0,0));
        for(int i=0;i<4096;i++) assertTrue(b.frame(32,MINUTE-1));
        assertFalse(b.frame(32,MINUTE));
        assertFalse(b.frame(32,MINUTE*60));
        assertTrue(b.frame(32,MINUTE*61));
        assertFalse(b.song(128,MINUTE*61));
    }

    @Test public void transferEstimateUsesCurrentSpeedAndDoesNotHideValidation() {
        UUID id=UUID.randomUUID();
        Asset asset=new Asset("asset://"+"0".repeat(64)+".ogg");
        var job=new GameAsset(asset,id,false,RelayBudget.BLOCK*20,1);
        assertEquals(1,job.secondsLeft(job.started));
        job.receive(new StageParcel(id,false,0,new byte[RelayBudget.BLOCK]));
        assertEquals(38,job.secondsLeft(job.started+2_000_000_000L));
        assertEquals(5,job.percent());
        job.close();
    }

    @Test public void separatelyBoundedParcelsAndJobs() {
        UUID id=UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,()->new StageParcel(id,false,0,new byte[RelayBudget.BLOCK+1]));
        assertThrows(IllegalArgumentException.class,()->new StageParcel(id,true,0,new byte[257]));
        assertThrows(IllegalArgumentException.class,()->new StageParcel(id,false,-1,new byte[1]));
        Asset asset=new Asset("asset://"+"0".repeat(64)+".ogg");
        assertThrows(IllegalArgumentException.class,()->new GameAsset(asset,id,false,8*1024*1024+1,8));
        var job=new GameAsset(asset,id,false,RelayBudget.BLOCK+25,1);
        assertThrows(IllegalStateException.class,()->job.receive(new StageParcel(id,false,0,new byte[17])));
        assertThrows(IllegalStateException.class,()->job.receive(new StageParcel(id,false,1,new byte[25])));
        job.receive(new StageParcel(id,false,0,new byte[RelayBudget.BLOCK]));
        assertThrows(IllegalStateException.class,()->job.receive(new StageParcel(id,false,0,new byte[25])));
        job.close();
        assertThrows(IllegalStateException.class,()->job.receive(new StageParcel(id,false,1,new byte[25])));
    }
}
