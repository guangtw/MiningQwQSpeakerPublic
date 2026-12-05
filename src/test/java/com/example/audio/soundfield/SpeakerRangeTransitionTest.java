package com.example.audio.soundfield;

import com.example.audio.SpeakerAudibility;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.nio.file.Path;
import java.util.List;
import static org.junit.Assert.*;

public class SpeakerRangeTransitionTest {
    @Test public void configuredRangeRetainsFullGainAndOuterTailConvergesToSilence() {
        for (int range : new int[]{8, 32, 64}) {
            assertEquals(1f, SpeakerAudibility.rangeGain(0, range), 0f);
            assertEquals(1f, SpeakerAudibility.rangeGain(range, range), 0f);
            float previous = 1f;
            for (int step = range * 10 + 1; step < SpeakerAudibility.DELIVERY_RADIUS * 10; step++) {
                float gain = SpeakerAudibility.rangeGain(step / 10.0, range);
                assertTrue("distance gain must remain positive and monotonic", gain > 0 && gain <= previous);
                previous = gain;
            }
            assertTrue("tail must already be inaudible at 127.9 blocks", previous < 1e-5f);
            assertEquals(0f, SpeakerAudibility.rangeGain(SpeakerAudibility.DELIVERY_RADIUS, range), 0f);
            assertEquals(0f, SpeakerAudibility.rangeGain(160, range), 0f);
        }
    }

    @Test public void crossingTheFormerEdgeOnFootKeepsTheToneAndRoomSendContinuous() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() { return Path.of("build","test-game").toAbsolutePath(); }
        });
        var bank=new ParameterBank();
        var mixer=new SoundfieldRenderer(SoundfieldConfig.defaults(),bank);
        mixer.open(48000,2);
        var cabinet=new SoundfieldEngine.MergedRadiator();
        cabinet.pos=BlockPos.ORIGIN; cabinet.range=32; cabinet.volume01=0.7f; cabinet.role=RadiatorRole.SURROUND;
        var params=new ParameterBank.RadiatorParams();
        params.pos=cabinet.pos; params.range=32; params.volume01=0.7f; params.active=true;
        var room=RoomEstimate.outdoorish();
        var ear=new ListenerState();
        byte[] pcm=new byte[512*4];
        double oldEdge=0, furthest=0, send=0, previous=0, largestStep=0;
        for (int block=0;block<800;block++) {
            // Walk through 48 and return, advancing geometry even between propagation snapshots.
            double distance=44+Math.min(block,799-block)*0.04;
            ear.set(0,0,-distance,0,0);
            if (block%40==0) {
                var selected=SoundfieldEngine.selectAudible(List.of(cabinet),ear,48);
                bank.publish(room,selected.isEmpty()?new ParameterBank.RadiatorParams[0]:
                        new ParameterBank.RadiatorParams[]{params});
            }
            for (int i=0;i<512;i++) {
                short value=(short)(7000*Math.sin(2*Math.PI*(block*512+i)/48.0));
                pcm[4*i]=pcm[4*i+2]=(byte)value; pcm[4*i+1]=pcm[4*i+3]=(byte)(value>>8);
            }
            mixer.process(pcm,512,ear);
            double direct=mixer.debugDirectRms();
            if(block==100) oldEdge=direct;
            if(block==399) {furthest=direct; send=mixer.debugRoomExcitationRms();}
            if(block>90 && previous>0 && direct>0)
                largestStep=Math.max(largestStep,Math.abs(20*Math.log10(direct/previous)));
            previous=direct;
        }
        mixer.close();
        System.out.printf("DISTANCE direct@48 %.7f @60 %.7f room@60 %.7f maxStep %.3fdB%n",
                oldEdge,furthest,send,largestStep);
        assertTrue("old range edge must remain audible",oldEdge>1e-4 && furthest>1e-5 && send>1e-6);
        assertTrue("no sudden level jump walking in either direction",largestStep<1.0);
    }
}
