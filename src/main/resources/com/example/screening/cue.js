'use strict';

// Controller for the operator's explicitly armed HTMLMediaElement. It never
// moves the show clock. A pulse along one uninterrupted run has a constant
// server timestamp minus media offset, even when packets arrive in a burst.
class StageCueClock {
    constructor() {
        this.anchor = null;
        this.seekingSince = null;
        this.settled = -Infinity;
        this.cost = 0;
    }

    seeked(now) {
        if (this.seekingSince === null) return;
        const elapsed = Math.max(0, now - this.seekingSince);
        this.cost = Math.min(180, (this.cost + elapsed) / 2);
        this.seekingSince = null;
        this.settled = now;
    }

    // All clock values in this function are milliseconds. Return null to
    // preserve the current decoder queue, or an absolute position in seconds.
    locate(video, play, targetMs, anchor, now) {
        const continuation = play && !video.paused && this.anchor === anchor;
        this.anchor = play ? anchor : null;
        const drift = targetMs - video.currentTime * 1000;
        if (Math.abs(drift) <= (continuation ? 220 : 35)) return null;
        // A normal sync pulse must not interrupt a seek, or mute the soundtrack
        // again before the decoder has played a full interval. Actual edits,
        // jumps, pauses and loops bypass this recovery window.
        if (continuation && (video.seeking || now - this.settled < 1000)) return null;
        this.seekingSince = now;
        // Compensate only a measured cost during forward drift correction.
        // Never offset an explicit cue, the start of a run or a paused frame.
        const lead = continuation && drift > 0 ? this.cost : 0;
        return Math.min(Math.max(0,video.duration-.04), (targetMs + lead) / 1000);
    }
}
