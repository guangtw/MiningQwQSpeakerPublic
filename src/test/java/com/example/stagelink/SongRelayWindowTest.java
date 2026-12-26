package com.example.stagelink;

import java.util.UUID;
import org.junit.Test;

import static com.example.stagelink.SongRelayWindow.Action.*;
import static org.junit.Assert.*;

public class SongRelayWindowTest {
    private final SongRelayWindow window=new SongRelayWindow();
    private final UUID current=UUID.randomUUID(), next=UUID.randomUUID();

    private StageParcel block(int i) {
        return new StageParcel((i&1)==0 ? current : next,false,i/2,new byte[RelayBudget.BLOCK]);
    }

    private void fill() {
        for (int i=0;i<48;i++) assertEquals(SEND,window.admit(block(i)));
    }

    @Test public void oneDelayedServerTickDoesNotMakeTwoConcurrentSongsRestart() {
        fill();
        for (int i=48;i<68;i++) assertEquals(HELD,window.admit(block(i)));
        // A new interval is not additional credit for these 20 fragments.
        assertNull(window.poll());
        window.reset();
        for (int i=48;i<68;i++) {
            var arrived=window.poll();
            assertEquals(block(i).session(),arrived.session());
            assertEquals(i/2,arrived.index());
        }
        assertNull(window.poll());
        for (int i=68;i<96;i++) assertEquals(SEND,window.admit(block(i)));
        assertEquals(HELD,window.admit(block(96)));
    }

    @Test public void fullBufferDoesNotGrowOrAffectTheOtherListenerOnCancellation() {
        fill();
        for (int i=48;i<72;i++) assertEquals(HELD,window.admit(block(i)));
        assertEquals(REJECT,window.admit(block(72)));
        window.cancel(current);
        window.reset();
        for (int i=49;i<72;i+=2) {
            var packet=window.poll();
            assertEquals(next,packet.session());
            assertEquals(i/2,packet.index());
        }
        assertNull(window.poll());
    }

    @Test public void pendingTailIsDroppedOnWithdrawalAndCannotOvertakeEarlierBytes() {
        fill();
        assertEquals(HELD,window.admit(block(48)));
        window.reset();
        assertEquals(HELD,window.admit(block(49)));
        assertEquals(current,window.poll().session());
        window.cancel(next);
        assertNull(window.poll());
        assertEquals(SEND,window.admit(block(50)));
        assertEquals(REJECT,window.admit(new StageParcel(next,true,0,new byte[32])));
    }

    @Test public void steadyOverrunExhaustsTheBoundedQueueInsteadOfBorrowingAcrossWindows() {
        for (int second=0;second<3;second++) {
            window.reset();
            int forwarded=0;
            while (window.poll()!=null) forwarded++;
            for (int i=0;i<56;i++) {
                var result=window.admit(block(second*56+i));
                assertNotEquals(REJECT,result);
                if (result==SEND) forwarded++;
            }
            assertEquals(48,forwarded);
        }
        assertEquals(REJECT,window.admit(block(168)));
    }
}
