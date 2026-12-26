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
    private boolean waitingForPaint;

    void submitted(long at) { submitted=new Frame(at); }

    // A new WHEP subscription reuses the browser but has no decoded pixels yet.
    // Never start a new delay history from the previous track's paint or the
    // empty surface Chromium submits while replacing a MediaStream.
    void reset() {
        submitted=invalidated=displayed=null;
        waitingForPaint=false;
    }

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
        waitingForPaint=frame==null || frame.paint==0;
        if (waitingForPaint) return false;
        if (displayed==frame) return true;
        handoff.accept(frame.paint);
        displayed=frame;
        return false;
    }

    /** A paint can arrive during terrain or entity rendering. The frame is
     * already committed to live video, so drain once before the entire wall,
     * never between its tiles and never into the delay ring a second time. */
    void beforeTiles(LongConsumer handoff) {
        if (!waitingForPaint) return;
        waitingForPaint=false;
        var frame=submitted;
        if (frame==null || frame.paint==0 || frame==displayed) return;
        handoff.accept(frame.paint);
        displayed=frame;
    }
}
