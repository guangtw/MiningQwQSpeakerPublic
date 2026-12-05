package com.example.audio;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AudioSourceArbiterTest {

    @Test
    public void newerMusicOperationCanReplaceStageWithoutComparingSyntheticEpoch() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();

        assertEquals(AudioSourceArbiter.Decision.ACCEPT_MUSIC, arbiter.onMusic(17L));
        assertEquals(AudioSourceArbiter.Decision.ACCEPT_STAGE, arbiter.onAuthorizedStage());
        assertEquals(AudioSourceArbiter.Decision.ACCEPT_MUSIC, arbiter.onMusic(18L));
    }

    @Test
    public void stageRejectsLateMusicFromSupersededEpoch() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();
        arbiter.onMusic(17L);
        arbiter.onAuthorizedStage();

        assertEquals(AudioSourceArbiter.Decision.REJECT_STALE, arbiter.onMusic(17L));
        assertEquals(AudioSourceArbiter.Owner.STAGE_WEB, arbiter.owner());
    }

    @Test
    public void musicRejectsOlderSameSourceEpoch() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();
        arbiter.onMusic(17L);

        assertEquals(AudioSourceArbiter.Decision.REJECT_STALE, arbiter.onMusic(16L));
    }

    @Test
    public void stageSequenceNeverBecomesMusicEpoch() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();
        arbiter.onMusic(17L);
        arbiter.onAuthorizedStage();

        assertEquals(17L, arbiter.latestMusicEpoch());
        assertEquals(AudioSourceArbiter.Decision.ACCEPT_MUSIC, arbiter.onMusic(18L));
    }

    @Test
    public void lateStageStopDoesNotClearNewMusicOwner() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();
        arbiter.onMusic(17L);
        arbiter.onAuthorizedStage();
        arbiter.onMusic(18L);

        arbiter.clearStageIfOwned();

        assertEquals(AudioSourceArbiter.Owner.MUSIC, arbiter.owner());
    }

    @Test
    public void endedStageStillRejectsMusicEpochItSuperseded() {
        AudioSourceArbiter arbiter = new AudioSourceArbiter();
        arbiter.onMusic(17L);
        arbiter.onAuthorizedStage();
        arbiter.clearStageIfOwned();

        assertEquals(AudioSourceArbiter.Decision.REJECT_STALE, arbiter.onMusic(17L));
        assertEquals(AudioSourceArbiter.Decision.ACCEPT_MUSIC, arbiter.onMusic(18L));
    }
}
