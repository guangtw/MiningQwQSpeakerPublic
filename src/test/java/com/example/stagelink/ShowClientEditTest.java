package com.example.stagelink;

import com.example.block.ShowTimeline.Program;
import net.minecraft.util.math.BlockPos;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.example.stagelink.StageSignal.Kind.*;

public class ShowClientEditTest {
    private static StageSignal state(BlockPos pos,long revision,String mode) {
        var program=Program.EMPTY;
        long now=System.currentTimeMillis();
        String body=mode+"|0|"+now+"|"+program.duration()+"|0|"+now+"|"+program.encode();
        return new StageSignal(SHOW_STATE,new UUID(revision,pos.asLong()),body);
    }

    @Test public void anotherOperatorsEditBetweenPressAndReleaseInvalidatesTheIndex() {
        var packets=new ArrayList<StageSignal>();
        var client=new ShowClient(packets::add);
        var desk=new BlockPos(1,64,-3);
        client.request(desk);
        client.receive(state(desk,4,"STOPPED"));
        long seen=client.score(desk).revision();
        client.receive(state(desk,5,"STOPPED"));
        assertFalse(client.edit(desk,seen,"move|2|12000"));
        assertFalse(client.edit(desk,seen,"delete|2"));
        assertEquals(1,packets.size());
        assertTrue(client.edit(desk,5,"move|2|12000"));
        var request=packets.getLast();
        assertEquals(SHOW_REQUEST,request.kind());
        assertEquals(new UUID(5,desk.asLong()),request.session());
        assertEquals("move|2|12000",request.body());
    }

    @Test public void startingAShowOrChangingWorldCancelsPendingEdits() {
        var packets=new ArrayList<StageSignal>();
        var client=new ShowClient(packets::add);
        var desk=BlockPos.ORIGIN;
        client.tick(new Object());
        client.request(desk);
        client.receive(state(desk,4,"PLAYING"));
        assertFalse(client.edit(desk,4,"delete|1"));
        client.receive(state(desk,4,"PAUSED"));
        assertFalse(client.edit(desk,4,"length|2000"));
        client.receive(state(desk,4,"STOPPED"));
        assertFalse(client.edit(new BlockPos(0,0,1),4,"loop"));
        client.tick(new Object());
        assertFalse(client.edit(desk,4,"loop"));
        assertEquals(1,packets.size());
    }
}
