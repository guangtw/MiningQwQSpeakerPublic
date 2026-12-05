package com.example.audio.soundfield.dsp;

import com.example.audio.SoundProfile;
import com.example.audio.soundfield.RadiatorRole;

/**
 * 角色频带 + 预设音色 + 系统互补分频：
 * <ul>
 *   <li>SUB：低通 + 平行压缩 + 限幅 → 只负责低频</li>
 *   <li>环绕/线阵「完整」：全频；若场上有超低则高通交出低频；有高音则轻切空气交给高音单元</li>
 *   <li>高音：高通 + 空气架，叠加而不是抢总线</li>
 * </ul>
 * 关键：加超低/高音不应再靠总线压环绕，而应频带互补。
 */
public final class RoleBandProcessor {
    private final LinkwitzRileyCrossover xo = new LinkwitzRileyCrossover();
    private final LinkwitzRileyCrossover.Biquad subsonicHp = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad fullHp = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad tweeterHp = new LinkwitzRileyCrossover.Biquad();
    /** 人声预设的宽带低中频清理；整曲处理必须比独立人声 EQ 更克制。 */
    private final LinkwitzRileyCrossover.Biquad vocalMudCut = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad airShelf = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad presence = new LinkwitzRileyCrossover.Biquad();
    /** 有超低时：全频单元交出低频（与 sub 分频点对齐） */
    private final LinkwitzRileyCrossover.Biquad companionHp1 = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad companionHp2 = new LinkwitzRileyCrossover.Biquad();
    /** 有高音单元时：全频轻收空气，让高音「加甜」而非叠刺 */
    private final LinkwitzRileyCrossover.Biquad companionAirCut = new LinkwitzRileyCrossover.Biquad();
    private final EnvelopeCompressor parallelComp = new EnvelopeCompressor();
    private final LookaheadLimiter subLimiter = new LookaheadLimiter(48);

    private RadiatorRole role = RadiatorRole.SURROUND;
    private SoundProfile profile = SoundProfile.FULL;
    private float parallelMix = 0.35f;
    private float dryMix = 0.72f;
    private float trim = 1f;
    private boolean useAir = true;
    private boolean usePresence = false;
    private boolean useVocalMudCut = false;
    /** 0..1：系统内是否启用互补高通（有超低） */
    private float companionSubBlend;
    /** 0..1：系统内是否把空气交给高音单元 */
    private float companionTweeterBlend;

    public void configure(float sampleRate, RadiatorRole role, float subXoHz, float tweeterHpHz) {
        configure(sampleRate, role, subXoHz, tweeterHpHz, SoundProfile.FULL);
    }

    public void configure(
            float sampleRate,
            RadiatorRole role,
            float subXoHz,
            float tweeterHpHz,
            SoundProfile profile) {
        float sr = Math.max(8000f, sampleRate);
        this.role = role != null ? role : RadiatorRole.SURROUND;
        this.profile = profile != null ? profile : SoundProfile.FULL;
        // 分频略低：超低只管 80Hz 下冲击，中低频仍由环绕撑着
        float subFc = Math.min(95f, Math.max(70f, subXoHz * 0.85f));
        float twFc = Math.min(2200f, Math.max(1600f, tweeterHpHz * 0.85f));

        xo.configure(sr, subFc);
        subsonicHp.setHighpass(sr, 28f, 0.707f);
        fullHp.setHighpass(sr, 40f, 0.707f);
        tweeterHp.setHighpass(sr, twFc, 0.707f);

        // LR4 式互补高通（两级 Butterworth）
        companionHp1.setHighpass(sr, subFc, 0.707f);
        companionHp2.setHighpass(sr, subFc, 0.707f);
        // 有高音时：环绕从 6k 起轻收，避免与高音叠刺/抢限幅
        companionAirCut.setHighshelf(sr, 6200f, 0.7f, -3.5f);

        parallelComp.configure(sr, 0.32f, 3.5f, 20f, 180f, 2.5f);
        subLimiter.configure(sr, 0.82f, 0.96f, 0.35f, 90f);
        parallelMix = 0.32f;
        dryMix = 0.78f;
        trim = 1.0f;
        useAir = true;
        usePresence = false;
        useVocalMudCut = false;

        vocalMudCut.setPeaking(sr, 350f, 0.8f, 0f);
        airShelf.setHighshelf(sr, 7000f, 0.7f, 0f);
        presence.setPeaking(sr, 3500f, 1.0f, 0f);

        switch (this.role) {
            case SUBWOOFER -> {
                useAir = false;
                // 略抬：因为环绕会交出低频，超低要能「更澎湃」
                trim = 1.18f;
            }
            case TWEETER -> {
                applyProfileAir(sr, true);
                trim = 1.08f;
            }
            case LINE_ARRAY, SURROUND -> {
                applyProfileAir(sr, false);
                trim = this.role == RadiatorRole.SURROUND ? 1.0f : 1.02f;
            }
        }
    }

    /**
     * 系统互补混合量（由渲染器按场上角色平滑后写入，每样本可变）。
     *
     * @param subBlend     有超低时 → 1，全频高通交出低音
     * @param tweeterBlend 有高音时 → 1，全频轻收空气
     */
    public void setCompanionBlend(float subBlend, float tweeterBlend) {
        this.companionSubBlend = clamp01(subBlend);
        this.companionTweeterBlend = clamp01(tweeterBlend);
    }

    private void applyProfileAir(float sr, boolean tweeterUnit) {
        switch (profile) {
            case FULL -> {
                // 空气感保留，但比旧版更克制，避免叠限幅
                airShelf.setHighshelf(sr, tweeterUnit ? 6500f : 7500f, 0.7f, tweeterUnit ? 2.5f : 1.6f);
                presence.setPeaking(sr, tweeterUnit ? 5200f : 3800f, 1.05f, tweeterUnit ? 1.4f : 0.8f);
                useAir = true;
                usePresence = true;
            }
            case TREBLE, DIAMOND_TWEETER_BW -> {
                airShelf.setHighshelf(sr, 6000f, 0.7f, 2.8f);
                presence.setPeaking(sr, 5500f, 1.1f, 1.6f);
                useAir = true;
                usePresence = true;
            }
            case VOCAL -> {
                // 完整混音上的保守人声前移：轻清 300-600 Hz、宽抬可懂度区，齿音区不过量。
                vocalMudCut.setPeaking(sr, 350f, 0.8f, -1.4f);
                presence.setPeaking(sr, 3000f, 0.85f, 1.7f);
                airShelf.setHighshelf(sr, 9000f, 0.7f, 0.4f);
                useVocalMudCut = true;
                useAir = true;
                usePresence = true;
            }
            case AMBIENT -> {
                airShelf.setHighshelf(sr, 7500f, 0.7f, 0.6f);
                presence.setPeaking(sr, 3500f, 0.9f, 0.3f);
                useAir = true;
                usePresence = true;
                trim *= 0.95f;
            }
            case BASS_HEAVY, DEVIALET_BASS -> {
                airShelf.setHighshelf(sr, 8000f, 0.7f, -0.5f);
                useAir = true;
                usePresence = false;
            }
            default -> {
                airShelf.setHighshelf(sr, 7000f, 0.7f, 1.0f);
                useAir = true;
                usePresence = false;
            }
        }
    }

    public float process(float x) {
        if (!Float.isFinite(x)) {
            return 0f;
        }
        return switch (role) {
            case SUBWOOFER -> processSub(x);
            case TWEETER -> processTweeter(x);
            case LINE_ARRAY, SURROUND -> processFull(x);
        };
    }

    private float processSub(float x) {
        float y = subsonicHp.process(x);
        y = xo.low(y);
        float dry = y * dryMix;
        float wet = parallelComp.process(y) * parallelMix;
        y = (dry + wet) * trim;
        y = subLimiter.process(y);
        return Float.isFinite(y) ? y : 0f;
    }

    private float processFull(float x) {
        float y = fullHp.process(x);

        // 始终跑互补高通保持状态，再按 blend 混合 → 放置超低时无咔哒
        float yHp = companionHp2.process(companionHp1.process(y));
        float sb = companionSubBlend;
        if (sb > 1e-4f) {
            y = y * (1f - sb) + yHp * sb;
        }

        if (useVocalMudCut) {
            y = vocalMudCut.process(y);
        }
        if (usePresence) {
            y = presence.process(y);
        }
        if (useAir) {
            y = airShelf.process(y);
        }

        // 有高音单元：轻收空气，让 tweeter 贡献「甜美」而非叠刺
        float yCut = companionAirCut.process(y);
        float tb = companionTweeterBlend;
        if (tb > 1e-4f) {
            y = y * (1f - tb) + yCut * tb;
        }

        return y * trim;
    }

    private float processTweeter(float x) {
        float y = tweeterHp.process(x);
        if (usePresence) {
            y = presence.process(y);
        }
        if (useAir) {
            y = airShelf.process(y);
        }
        return y * trim;
    }

    public void reset() {
        xo.reset();
        subsonicHp.reset();
        fullHp.reset();
        tweeterHp.reset();
        vocalMudCut.reset();
        airShelf.reset();
        presence.reset();
        companionHp1.reset();
        companionHp2.reset();
        companionAirCut.reset();
        parallelComp.reset();
        subLimiter.reset();
        companionSubBlend = 0f;
        companionTweeterBlend = 0f;
    }

    public boolean isSub() {
        return role == RadiatorRole.SUBWOOFER;
    }

    public RadiatorRole role() {
        return role;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, v));
    }
}
