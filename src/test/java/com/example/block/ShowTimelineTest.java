package com.example.block;

import com.example.block.ShowTimeline.*;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class ShowTimelineTest {
    @Test public void simultaneousCuesPersistButTransportAndCredentialsDoNot() {
        var score=Program.EMPTY.put(new Cue(3000,Lane.MIX,"80,90,0,100"))
                .put(new Cue(0,Lane.SONG,"sl-"+"a".repeat(64)))
                .put(new Cue(0,Lane.LIGHT,"2")).put(new Cue(0,Lane.FILM,"play"));
        var original=new ShowTimeline();
        original.replace(score);
        var map=new HashMap<String,String>();
        original.save(map::put);
        assertEquals(Set.of(ShowTimeline.KEY),map.keySet());
        var restored=new ShowTimeline();
        restored.load(map::get);
        assertEquals(score,restored.program());
        assertEquals(Lane.SONG,score.cues().getFirst().lane());
        assertArrayEquals(new int[]{80,90,0,100},score.latest(Lane.MIX,3200).gains());
        assertNull(score.latest(Lane.MIX,2900));
        assertThrows(IllegalArgumentException.class,()->new Cue(100,Lane.SONG,"file:///home/secret"));
        assertThrows(IllegalArgumentException.class,()->new Cue(100,Lane.FILM,"https://example.org/"));
        assertThrows(IllegalArgumentException.class,()->new Cue(100,Lane.MIX,"100,2,0,110"));
        assertThrows(IllegalArgumentException.class,()->new Cue(100,Lane.MIX,"open"));
        assertThrows(IllegalArgumentException.class,()->new Cue(100,Lane.LIGHT,"4"));
        restored.load(k->"AAAA");
        assertEquals(Program.EMPTY,restored.program());
    }

    @Test public void packetAndNbtAreBoundedEvenForMaximumSize() {
        Program score=Program.EMPTY;
        for(int i=0; i<ShowTimeline.LIMIT; i++) score=score.put(new Cue(i*100,Lane.SONG,"x".repeat(112)));
        assertTrue(score.encode().length()+128<16384);
        assertEquals(score,Program.decode(score.encode()));
        final var full=score;
        assertThrows(IllegalArgumentException.class,()->full.put(new Cue(0,Lane.MIX,"1,0,0,0")));
        assertThrows(IllegalArgumentException.class,()->full.move(1,0));
        assertThrows(IllegalArgumentException.class,()->full.resize(1000));
        assertThrows(IllegalArgumentException.class,()->Program.decode("A".repeat(16000)));
        assertThrows(IllegalArgumentException.class,()->Program.decode(full.encode()+"AAAA"));
        assertEquals(96,score.put(new Cue(0,Lane.SONG,"")).cues().size());
        assertEquals(95,score.remove(40).cues().size());
        assertEquals(10_000,score.move(0,10_000).cues().getLast().at());
    }

    @Test public void nonZeroStartLateJoinPauseAndLoopUseOneAnchor() {
        var score=Program.EMPTY.resize(10_000);
        var playback=new Transport(Mode.PLAYING,5000,100_000);
        assertEquals(new Frame(5000,0,false),playback.frame(score,98_000));
        assertEquals(new Frame(6101,0,false),playback.frame(score,101_101));
        assertEquals(new Frame(10_000,0,true),playback.frame(score,105_000));
        assertEquals(new Frame(0,1,false),playback.frame(score.toggleLoop(),105_000));
        assertEquals(new Frame(90,2,false),playback.frame(score.toggleLoop(),115_090));
        assertEquals(new Frame(6101,0,false),new Transport(Mode.PAUSED,6101,101_101).frame(score,888_888));
    }

    @Test public void movieLocationSurvivesSkippedTicksAndBackwardsSeeks() {
        var p=Program.EMPTY.put(new Cue(2000,Lane.FILM,"play")).put(new Cue(6500,Lane.FILM,"hold"))
                .put(new Cue(8000,Lane.FILM,"play")).put(new Cue(11000,Lane.FILM,"out"))
                .put(new Cue(12200,Lane.FILM,"play"));
        assertEquals(Video.OUT,p.video(1999,true));
        assertEquals(new Video("hold",4500),p.video(7200,true));
        assertEquals(new Video("play",6500),p.video(10000,true));
        assertEquals(new Video("hold",6500),p.video(10000,false));
        assertEquals(Video.OUT,p.video(11200,true));
        assertEquals(new Video("play",1500),p.video(13700,true));
        assertEquals(new Video("play",200),p.video(2200,true));
    }
}
