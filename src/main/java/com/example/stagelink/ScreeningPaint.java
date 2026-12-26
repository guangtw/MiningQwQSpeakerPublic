package com.example.stagelink;

import java.util.function.LongConsumer;

/** CEF paints and the viewer's frame notification both arrive off-thread.
 * Each subscription has its own handoff. A client tick need not occur
 * between the notification and the actual paint. No pixel data is held. */
final class ScreeningPaint {
    private static final class Frame {
        final long at;
        volatile long paint;
        Frame(long at) { this.at=at; }
    }

    private volatile Frame submitted;
    // Owned by the client/render thread only.
    private Frame invalidated, displayed;

    void submitted(long at) { submitted=new Frame(at); }

    void painted(boolean popup,long now) {
        var frame=submitted;
        if (!popup && frame!=null && frame.paint==0 && now-frame.at>=0) frame.paint=now;
    }

    boolean requestRepaint() {
        var frame=submitted;
        if (frame==null || frame==invalidated || frame.paint!=0) return false;
        invalidated=frame;
        return true;
    }

    boolean historyReady(LongConsumer handoff) {
        var frame=submitted;
        if (frame==null || frame.paint==0) return false;
        if (displayed==frame) return true;
        handoff.accept(frame.paint);
        displayed=frame;
        return false;
    }
}
