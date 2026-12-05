package com.example.audio;

/**
 * 客户端单个音箱的音源所有权仲裁。
 * <p>
 * 音乐 epoch 只在 MUSIC 域内比较；网页会话的 synthetic epoch 不得写入这里。
 */
public final class AudioSourceArbiter {

    public enum Owner {
        NONE,
        MUSIC,
        STAGE_WEB
    }

    public enum Decision {
        ACCEPT_MUSIC,
        ACCEPT_STAGE,
        REJECT_STALE
    }

    private Owner owner = Owner.NONE;
    private long latestMusicEpoch;
    private long stageMusicEpochFloor;

    public synchronized Decision onMusic(long epoch) {
        long normalizedEpoch = Math.max(1L, epoch);
        if (owner != Owner.MUSIC && normalizedEpoch <= stageMusicEpochFloor) {
            return Decision.REJECT_STALE;
        }
        if (owner == Owner.MUSIC && normalizedEpoch < latestMusicEpoch) {
            return Decision.REJECT_STALE;
        }

        latestMusicEpoch = Math.max(latestMusicEpoch, normalizedEpoch);
        owner = Owner.MUSIC;
        return Decision.ACCEPT_MUSIC;
    }

    public synchronized Decision onAuthorizedStage() {
        stageMusicEpochFloor = latestMusicEpoch;
        owner = Owner.STAGE_WEB;
        return Decision.ACCEPT_STAGE;
    }

    public synchronized void clearStageIfOwned() {
        if (owner == Owner.STAGE_WEB) {
            owner = Owner.NONE;
        }
    }

    public synchronized Owner owner() {
        return owner;
    }

    public synchronized long latestMusicEpoch() {
        return latestMusicEpoch;
    }
}
