package com.example.audio.soundfield.render;

import com.example.audio.SoundProfile;
import com.example.audio.SpeakerAudibility;
import com.example.audio.SpeakerChannelMode;
import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.RadiatorRole;
import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.dsp.BinauralMapper;
import com.example.audio.soundfield.dsp.CascadeLowpass;
import com.example.audio.soundfield.dsp.DirectionalEarlyReflections;
import com.example.audio.soundfield.dsp.DiscreteReflectionBalance;
import com.example.audio.soundfield.dsp.DistantWallReflections;
import com.example.audio.soundfield.dsp.FeedbackDelayNetwork;
import com.example.audio.soundfield.dsp.FractionalDelay;
import com.example.audio.soundfield.dsp.LinkedPeakLimiter;
import com.example.audio.soundfield.dsp.LinkwitzRileyCrossover;
import com.example.audio.soundfield.dsp.LookaheadLimiter;
import com.example.audio.soundfield.dsp.OnePoleLowpass;
import com.example.audio.soundfield.dsp.OnePoleSmoother;
import com.example.audio.soundfield.dsp.RadiationPattern;
import com.example.audio.soundfield.dsp.RoleBandProcessor;
import com.example.audio.soundfield.dsp.SlapEcho;
import com.example.audio.soundfield.dsp.SpeakerAlignment;
import com.example.audio.soundfield.dsp.SpecularEchoes;
import com.example.audio.soundfield.propagation.WallReturnSolver;
import com.example.audio.soundfield.dsp.WallTransmissionFilter;
import com.example.audio.soundfield.propagation.DirectPathSolver;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.RoomSemantics;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;

import java.util.Arrays;
import java.util.List;

/**
 * 声场混音器：干声双耳 + 软件湿声（FDN / 早反射 / 拍击）混入主总线。
 * 输出由 {@link com.example.audio.soundfield.SoundfieldPipeline} 写 JavaSound。
 */
final class ConcertFieldRenderer {
    private static final int MAX_VOICES = 48;
    private final int[] boundSlots = new int[MAX_VOICES];
    private final DirectionalEarlyReflections directionalEarly = new DirectionalEarlyReflections();
    private final float[] earlyLR = new float[2];
    private final OnePoleSmoother measuredWallBlend = new OnePoleSmoother(0f, 48000f, 160f);
    private final float[] wallLR = new float[2];

    private static final class RoleMixState {
        final OnePoleSmoother sub = new OnePoleSmoother(0f, 44100f, 180f);
        final OnePoleSmoother tw = new OnePoleSmoother(0f, 44100f, 180f);
        final OnePoleSmoother lineNorm = new OnePoleSmoother(1f, 44100f, 160f);
        final OnePoleSmoother surNorm = new OnePoleSmoother(1f, 44100f, 160f);
        final OnePoleSmoother twNorm = new OnePoleSmoother(1f, 44100f, 160f);
        final OnePoleSmoother subNorm = new OnePoleSmoother(1f, 44100f, 160f);
        float subTarget, twTarget, lineTarget, surTarget, twNormTarget, subNormTarget;
        float subValue, twValue, lineValue, surValue, twNormValue, subNormValue;

        RoleMixState(float sampleRate) {
            sub.setTau(sampleRate, 220f);
            tw.setTau(sampleRate, 220f);
            lineNorm.setTau(sampleRate, 160f);
            surNorm.setTau(sampleRate, 160f);
            twNorm.setTau(sampleRate, 160f);
            subNorm.setTau(sampleRate, 160f);
        }

        void setCounts(int lines, int surrounds, int tweeters, int subwoofers) {
            subTarget = subwoofers > 0 ? 1f : 0f;
            twTarget = tweeters > 0 ? 1f : 0f;
            lineTarget = sameRoleNorm(lines);
            surTarget = sameRoleNorm(surrounds);
            twNormTarget = sameRoleNorm(tweeters);
            subNormTarget = sameRoleNorm(subwoofers);
        }

        // All cabinets in this field share one programme. Sum gains coherently, while a
        // distant or muted cabinet should neither steal bass nor turn down the nearest pair.
        boolean initialized;
        void balance(VoiceDsp[] voices, int[] slots, int count) {
            float mainSum = 0, subSum = 0, highSum = 0, mainPeak = 0, subPeak = 0, highPeak = 0;
            for (int i = 0; i < count; i++) {
                VoiceDsp v = voices[slots[i]];
                if (v.targetActive == 0) continue;
                float g = v.targetGain;
                if (v.role == RadiatorRole.SUBWOOFER) {
                    subSum += g;
                    subPeak = Math.max(subPeak, g);
                } else if (v.role == RadiatorRole.TWEETER) {
                    highSum += g;
                    highPeak = Math.max(highPeak, g);
                } else {
                    mainSum += g;
                    mainPeak = Math.max(mainPeak, g);
                }
            }
            lineTarget = surTarget = coherentScale(mainSum, mainPeak);
            subNormTarget = coherentScale(subSum, subPeak);
            twNormTarget = coherentScale(highSum, highPeak);
            float reference = Math.max(0.001f, mainSum * lineTarget);
            subTarget = Math.min(1f, subSum * subNormTarget * 1.15f / reference);
            twTarget = Math.min(1f, highSum * twNormTarget * 1.5f / reference);
            if (!initialized && count > 0) {
                // Start with the correct normalization even for 32 speakers starting on the same downbeat.
                lineNorm.reset(lineTarget);
                surNorm.reset(surTarget);
                twNorm.reset(twNormTarget);
                subNorm.reset(subNormTarget);
                sub.reset(subTarget);
                tw.reset(twTarget);
                initialized = true;
            }
        }

        private static float coherentScale(float sum, float peak) {
            if (peak < 1e-6f) return 1f;
            float count = sum / peak;
            return Math.min(1f, (1f + 0.95f * (1f - (float)Math.exp(-(count - 1f)))) / count);
        }

        void advance() {
            subValue = sub.process(subTarget);
            twValue = tw.process(twTarget);
            lineValue = lineNorm.process(lineTarget);
            surValue = surNorm.process(surTarget);
            twNormValue = twNorm.process(twNormTarget);
            subNormValue = subNorm.process(subNormTarget);
        }
    }
    private static final int DELAY_CAP = 1 << 16;
    private static final float REF_DIST = 8f;

    private final SoundfieldConfig config;
    private final LookaheadLimiter lfeBusLimiter = new LookaheadLimiter(48);
    private final LinkedPeakLimiter mainBusLimiter = new LinkedPeakLimiter();
    private final FeedbackDelayNetwork fdn = new FeedbackDelayNetwork();
    /** 大洞/场馆拍击回声 */
    private final SlapEcho slapEcho = new SlapEcho();
    private final DistantWallReflections distantWalls = new DistantWallReflections();
    private final RoomFieldPresenceController roomPresence = new RoomFieldPresenceController();
    private final FractionalDelay earlyTapL = new FractionalDelay(1 << 14);
    private final FractionalDelay earlyTapR = new FractionalDelay(1 << 14);
    /** 湿声总线空气吸收：多极点，真实洞穴 HF 更快消失 */
    private final LinkwitzRileyCrossover.Biquad roomBassCut = new LinkwitzRileyCrossover.Biquad();
    private final CascadeLowpass wetAirLp = new CascadeLowpass(2);
    /**
     * 离散路径专用：early/slap 入线前再砍高频。
     * 一阶低通杀不掉镲片/齿音；抢戏感主要来自频谱拷贝而非 depth。
     */
    private final CascadeLowpass earlyLp = new CascadeLowpass(3);
    private final CascadeLowpass slapPreLp = new CascadeLowpass(2);
    /** 5kHz 高架衰减：专门压 sibilance / crash 进离散 delay */
    private final LinkwitzRileyCrossover.Biquad wetHfShelf = new LinkwitzRileyCrossover.Biquad();
    private final LinkwitzRileyCrossover.Biquad slapHfShelf = new LinkwitzRileyCrossover.Biquad();
    private final float[] linkedTmp = new float[2];
    private final float[] decoded = new float[2];
    private float previousDirectL, previousDirectR, heldL, heldR, continuity;
    private boolean missingInput;
    private final OnePoleSmoother echoDepthSmooth = new OnePoleSmoother(0f, 44100f, 180f);
    private final OnePoleSmoother distantWallDepthSmooth = new OnePoleSmoother(0f, 44100f, 220f);
    private final OnePoleSmoother earlyGainSmooth = new OnePoleSmoother(0f, 44100f, 180f);
    private final OnePoleSmoother wetAirHzSmooth = new OnePoleSmoother(4200f, 44100f, 250f);
    private final OnePoleSmoother echoTimeSmooth = new OnePoleSmoother(0.16f, 44100f, 280f);
    private final OnePoleSmoother earlyDelaySmooth = new OnePoleSmoother(0.012f, 44100f, 280f);
    private final OnePoleSmoother rtSmooth = new OnePoleSmoother(1.2f, 44100f, 400f);
    private final OnePoleSmoother mfpSmooth = new OnePoleSmoother(12f, 44100f, 400f);
    private final OnePoleSmoother densSmooth = new OnePoleSmoother(0.4f, 44100f, 350f);
    private final OnePoleSmoother hfSmooth = new OnePoleSmoother(0.85f, 44100f, 350f);

    private final VoiceDsp[] voices = new VoiceDsp[MAX_VOICES];
    /** 稳定键：每个声部槽绑定的音箱 BlockPos，避免 500ms 重排错绑 */
    private final BlockPos[] voiceKeys = new BlockPos[MAX_VOICES];
    private final float[] mixL = new float[2048];
    private final float[] mixR = new float[2048];
    /** 湿送 mono（EAX 路径；software 路径可忽略） */
    private final float[] wetMono = new float[2048];
    /** 只存远墙 + FDN，块末统一做慢速存在感校准；early/slap 明确排除。 */
    private final float[] lateRoomL = new float[2048];
    private final float[] lateRoomR = new float[2048];
    private final float[] reverbLR = new float[2];
    private final float[] slapLR = new float[2];
    private final float[] distantWallLR = new float[2];
    private final float[] biTmp = new float[3];

    private float sampleRate = 44100f;
    private int channelsIn = 2;
    private boolean outdoorDry;
    private boolean roomInitialized;
    private volatile float lastWetSmoothed;
    private volatile float lastDiscreteReflectionDepth;
    private volatile float lastDirectRms;
    private volatile float lastRoomExcitationRms;
    private volatile float lastLateRoomRms;
    private volatile float lastSlapRms;
    private volatile float lastRoomPresenceGain = 1f;
    private volatile RoomEstimate lastRoomSnapshot = RoomEstimate.outdoorish();
    private final OnePoleSmoother wetSmooth = new OnePoleSmoother(0f, 44100f, 200f);
    private final RoleMixState roleMix;
    final java.util.ArrayList<ParameterBank.RadiatorParams> routed = new java.util.ArrayList<>();
    byte[] pcm;
    RoomEstimate decayRoom;
    int tailFrames;

    ConcertFieldRenderer(SoundfieldConfig config, float sampleRate, int channels) {
        this.config = config;
        this.sampleRate = sampleRate;
        this.channelsIn = channels;
        roleMix = new RoleMixState(sampleRate);
        lfeBusLimiter.configure(this.sampleRate, 0.88f, 0.97f, 0.35f, 80f);
        lfeBusLimiter.reset();
        mainBusLimiter.configure(this.sampleRate, 0.93f, 0.995f, 0.25f, 55f);
        mainBusLimiter.reset();
        directionalEarly.configure(this.sampleRate);
        measuredWallBlend.setTau(this.sampleRate,160f);
        fdn.configure(this.sampleRate, 1.6f, Math.min(0.55f, config.wetMixCap), 0.018f);
        slapEcho.configure(this.sampleRate, 0.16f, 0.20f);
        distantWalls.configure(this.sampleRate, 0.16f, 0f);
        // 房间参数：块级 processBlock 用，τ 取 250–450ms，跨 500ms 采样无硬切
        echoDepthSmooth.setTau(this.sampleRate, 320f);
        distantWallDepthSmooth.setTau(this.sampleRate, 380f);
        earlyGainSmooth.setTau(this.sampleRate, 300f);
        wetAirHzSmooth.setTau(this.sampleRate, 350f);
        wetAirHzSmooth.reset(3200f);
        echoTimeSmooth.setTau(this.sampleRate, 380f);
        earlyDelaySmooth.setTau(this.sampleRate, 380f);
        rtSmooth.setTau(this.sampleRate, 450f);
        mfpSmooth.setTau(this.sampleRate, 450f);
        densSmooth.setTau(this.sampleRate, 400f);
        hfSmooth.setTau(this.sampleRate, 400f);
        wetSmooth.setTau(this.sampleRate, 380f);
        roomBassCut.setHighpass(this.sampleRate, 78f, 0.707f);
        wetAirLp.setCutoff(this.sampleRate, 3200f);
        earlyLp.setCutoff(this.sampleRate, 1800f);
        slapPreLp.setCutoff(this.sampleRate, 1400f);
        // 齿音/镲片区硬压：离散路径最怕 5–8k 拷贝
        wetHfShelf.setHighshelf(this.sampleRate, 4200f, 0.75f, -10f);
        slapHfShelf.setHighshelf(this.sampleRate, 4200f, 0.75f, -10f);
        // 开播必清湿声状态，避免上一首尾巴串进新歌开头
        clearWetReverbState();
    }

    /**
     * 清空 FDN / 拍击 / 早反射 / 湿声滤波状态。
     * 切歌、暂停 flush、会话结束时调用。
     */
    public synchronized void clearWetReverbState() {
        try {
            roomInitialized = false;
            fdn.clear();
        } catch (Throwable ignored) {
        }
        try {
            slapEcho.reset();
        } catch (Throwable ignored) {
        }
        try {
            distantWalls.reset();
        } catch (Throwable ignored) {
        }
        try {
            earlyTapL.clear();
            earlyTapR.clear();
        } catch (Throwable ignored) {
        }
        directionalEarly.clear();
        measuredWallBlend.reset(0f);
        for (VoiceDsp voice : voices)
            if (voice != null)
                voice.wallEcho.clear();
        previousDirectL = previousDirectR = continuity = 0;
        missingInput = false;
        roomBassCut.reset();
        wetAirLp.reset();
        earlyLp.reset();
        slapPreLp.reset();
        wetHfShelf.reset();
        slapHfShelf.reset();
        Arrays.fill(reverbLR, 0f);
        Arrays.fill(slapLR, 0f);
        Arrays.fill(distantWallLR, 0f);
        Arrays.fill(wetMono, 0f);
        Arrays.fill(lateRoomL, 0f);
        Arrays.fill(lateRoomR, 0f);
        Arrays.fill(mixL, 0f);
        Arrays.fill(mixR, 0f);
        roomPresence.reset();
        lastDirectRms = 0f;
        lastRoomExcitationRms = 0f;
        lastLateRoomRms = 0f;
        lastSlapRms = 0f;
        lastRoomPresenceGain = 1f;
    }

    void render(RoomEstimate room, int safeFrames, ListenerState listener) {
        applyRoom(room, safeFrames);
        boolean liveListener = listener != null && listener.valid;
        int lines = 0, surrounds = 0, tweeters = 0, subs = 0;
        for (var p : routed) {
            switch (p.role == null ? RadiatorRole.SURROUND : p.role) {
                case LINE_ARRAY -> lines++;
                case SURROUND -> surrounds++;
                case TWEETER -> tweeters++;
                case SUBWOOFER -> subs++;
            }
        }
        roleMix.setCounts(lines, surrounds, tweeters, subs);
        for (int v = 0; v < voices.length; v++) {
            if (voiceKeys[v] != null)
                voices[v].targetActive = 0;
        }
        for (var p : routed) {
            int slot = 0;
            while (slot < voices.length && !p.pos.equals(voiceKeys[slot])) slot++;
            if (slot == voices.length) {
                slot = findFreeVoiceSlot();
                if (slot < 0)
                    continue;
                voiceKeys[slot] = p.pos;
                if (voices[slot] == null) {
                    voices[slot] = new VoiceDsp();
                    voices[slot].configure(sampleRate, config);
                }
                voices[slot].resetSoft();
                if (lastRoomSnapshot.tracedEnergy) voices[slot].reverbSendSmooth.reset(p.reverbSend);
            }
            VoiceDsp voice = voices[slot];
            voice.targetActive = 1;
            voice.bindSlow(p, sampleRate, config, outdoorDry, lastRoomSnapshot.tracedEnergy);
            if (liveListener)
                voice.updateLiveGeometry(listener, p, sampleRate, config);
            else
                voice.updateFromSnapshotGeometry(p, sampleRate, config);
        }
        // A departed programme can ring for seconds alongside other concerts. Keep the
        // room and the fade, but drop idle delay lines instead of zeroing and pooling
        // them for the whole decay. A still-routed silent buffer keeps its pool.
        boolean retiring = config.naturalTuning && pcm == null;
        for (int v = 0; v < voices.length; v++) {
            if (voiceKeys[v] != null && voices[v].targetActive == 0 && voices[v].activeSmooth.get() < 1e-3f
                    && voices[v].gainSmooth.get() < 1e-3f) {
                voiceKeys[v] = null;
                if (!retiring) voices[v].resetSoft();
            }
            if (retiring && voiceKeys[v] == null) voices[v] = null;
        }

        int boundCount = 0;
        float totalRoomGain = 0f;
        float measuredRoomGain = 0f;
        for (int v = 0; v < MAX_VOICES; v++) {
            if (voiceKeys[v] != null) {
                boundSlots[boundCount++] = v;
                VoiceDsp voice = voices[v];
                if (!voice.band.isSub() && voice.targetActive > 0f) {
                    totalRoomGain += voice.targetRoomGain;
                    if (!voice.wallPaths.isEmpty()) measuredRoomGain += voice.targetRoomGain;
                }
                voices[v].wallEcho.prepare(voices[v].wallPaths, listener, safeFrames);
            }
        }
        if (config.naturalTuning) roleMix.balance(voices, boundSlots, boundCount);
        boolean measured = config.naturalTuning && lastRoomSnapshot.tracedEnergy;
        float field = measured ? lastRoomSnapshot.lateRefGain : RoomSemantics.diffuseFieldSupport(lastRoomSnapshot);
        // Traced paths already include propagation and wall loss. Only compatibility
        // inputs without a trace use the procedural early, slap and distant-wall layers.
        float earlyG=0, slapMix=0, distantWallMix=0, measuredCoverage=0, fdnBoost=1.55f;
        if (!measured) {
            float wetAmt = Math.max(0f, lastWetSmoothed);
            float earlyBase = MathHelper.clamp(earlyGainSmooth.get(), 0.05f, 2.0f);
            earlyG = earlyBase * (0.045f + 0.075f * wetAmt);
            fdnBoost = RoomSemantics.lateReverbOutputGain(lastRoomSnapshot, wetAmt);
            slapMix = DiscreteReflectionBalance.slapMix(wetAmt);
            if (config.naturalTuning) {
                // Preserve measured wall times and directions. Keep the synthetic delayed repeat behind them.
                float openness = RoomSemantics.outdoorDryness(lastRoomSnapshot);
                float roomSupport = 1f - 0.75f * openness;
                earlyG *= roomSupport;
                fdnBoost *= (0.94f - 0.23f * field) * roomSupport;
                slapMix *= (0.50f + 0.24f * field) * roomSupport;
            }
            // Once measured early paths are available, keep the synthetic wall clusters as a quiet
            // residual. Let their scattered energy seed the diffuse field instead of repeating the beat.
            measuredCoverage = measuredWallBlend.processBlock(field * measuredRoomGain / Math.max(1e-6f, totalRoomGain), safeFrames);
            distantWallMix = DiscreteReflectionBalance.distantWallMix(wetAmt) * (1f - 0.78f*measuredCoverage);
            slapMix *= 1f - 0.65f * measuredCoverage;
            if (config.naturalTuning) {
                earlyG *= 1f - 0.55f * measuredCoverage;
                distantWallMix *= 0.78f;
            }
            directionalEarly.prepare(lastRoomSnapshot, liveListener ? listener.yawDeg : 0f, sampleRate, safeFrames);
        }
        float directionalWeight = 0f;
        for (float energy : lastRoomSnapshot.wallEnergy) directionalWeight += energy;
        float diffuseEarly = 1f - 0.70f * Math.min(1f, directionalWeight);
        double directEnergy = 0.0;
        double roomExcitationEnergy = 0.0;
        double lateRoomEnergy = 0.0;
        double slapEnergy = 0.0;
        for (int i = 0; i < safeFrames; i++) {
            roleMix.advance();
            boolean hasSample = pcmAt(pcm, channelsIn, i, decoded);
            float roomWeightedSum = 0f;
            float roomWeightAbs = 0f;
            float roomWeightSq = 0f;
            float slapWeightedSum = 0f;
            float slapWeightAbs = 0f;
            float slapWeightSq = 0f;
            float sumL = 0f;
            float sumR = 0f;
            float lfeMono = 0f;
            float subRoom = 0f, wallL = 0f, wallR = 0f;

            for (int slot = 0; slot < boundCount; slot++) {
                int v = boundSlots[slot];
                VoiceDsp dsp = voices[v];
                float active = dsp.activeSmooth.process(dsp.targetActive);
                if (active < 1e-4f || (!config.naturalTuning && dsp.targetActive == 0f) || !hasSample) {
                    dsp.gainSmooth.process(0f);
                    dsp.feedIdle();
                    // A dropout stops excitation. Already travelling reflections still arrive on time.
                    dsp.wallEcho.process(0f, wallLR);
                    wallL += wallLR[0];
                    wallR += wallLR[1];
                    continue;
                }
                float sysSub = roleMix.subValue;
                float sysTw = roleMix.twValue;
                boolean sub = dsp.band.isSub();
                boolean tw = dsp.role == RadiatorRole.TWEETER;
                // 全频交出低频/空气；超低与高音自身不吃 companion
                float subBlend = (!sub && !tw) ? sysSub : 0f;
                float twBlend = (!sub && !tw) ? sysTw : 0f;
                dsp.band.setCompanionBlend(subBlend, twBlend);

                float inL = decoded[0];
                float inR = decoded[1];
                float mono = dsp.pickStereoFeed(inL, inR);
                mono = dsp.processBand(mono, subBlend, twBlend);

                float en = switch (dsp.role) {
                    case LINE_ARRAY -> roleMix.lineValue;
                    case SURROUND -> roleMix.surValue;
                    case TWEETER -> roleMix.twNormValue;
                    case SUBWOOFER -> roleMix.subNormValue;
                };
                // 超低独立轨：略抬电平实现「加炮更澎湃」，不靠总线去压中高
                float roleBus = sub ? 0.95f : 1f;
                // 有系统超低时，全频因高通损失一点响度，补回中高
                if (!sub && !tw && sysSub > 0.05f) {
                    roleBus *= 1f + 0.08f * sysSub;
                }
                // Manual alignment applies once, before the direct/room split.
                float delayedProgram = dsp.align(mono);

                float gTarget = dsp.targetGain * active * en * roleBus;
                float g = dsp.gainSmooth.process(gTarget);
                float delayedBase = delayedProgram * g;
                float wallMix = dsp.occlusionMixSmooth.process(dsp.targetOccluded ? 1f : 0f);
                float lowTx = dsp.wallLowSmooth.process(dsp.targetWallLowGain);
                float midTx = dsp.wallMidSmooth.process(dsp.targetWallMidGain);
                float cutoff = dsp.occlCutoffSmooth.process(dsp.targetOcclCutoff);
                if ((i & 31) == 0) {
                    dsp.wallFilter.setHighCutoff(cutoff);
                    if (wallMix > 0.001f)
                        dsp.roomTransmission.setCutoff(sampleRate, cutoff);
                }
                float wallDirect = dsp.wallFilter.process(delayedBase, sub, lowTx, midTx);
                float delayed = delayedBase * (1f - wallMix) + wallDirect * wallMix;

                if (!sub) {
                    float low = dsp.headLow.process(delayed);
                    float high = delayed - low;
                    float l = low + high * dsp.gainLSmooth.process(dsp.targetGainL);
                    float r = low + high * dsp.gainRSmooth.process(dsp.targetGainR);

                    // Both ears share one causal sample of latency at the median plane.
                    float itd = dsp.itdSmooth.process(dsp.targetItd);
                    float itdCap = Math.max(4f, sampleRate * 0.00067f);
                    itd = Math.max(-itdCap, Math.min(itdCap, itd));
                    float dL = 1f + Math.max(0f, itd);
                    float dR = 1f + Math.max(0f, -itd);
                    dsp.itdDelayL.setDelaySamples(dL);
                    dsp.itdDelayR.setDelaySamples(dR);
                    l = dsp.itdDelayL.process(l);
                    r = dsp.itdDelayR.process(r);

                    l = softVoiceGuard(l);
                    r = softVoiceGuard(r);
                    sumL += l;
                    sumR += r;
                    // 房间支路不继承直达距离/指向性；Channel 同样把 aux reverb 与 direct 分开。
                    float send = dsp.reverbSendSmooth.process(dsp.targetReverbSend);
                    float wallDiffuse = dsp.wallDiffuseSmooth.process(dsp.targetWallDiffuseScale);
                    float effectiveDiffuse = 1f + wallMix * (wallDiffuse - 1f);
                    float roomTarget = dsp.targetRoomGain * active * roleBus;
                    float roomGain = dsp.roomGainSmooth.process(roomTarget);
                    float roomWeight = roomGain * RoomFieldModel.enhancedSend(send) * effectiveDiffuse;
                    if (config.naturalTuning) roomWeight *= (float) Math.sqrt(en);
                    // 高音单元带着 presence/air 架，整段进 wet 会把齿音/镲片原样送进 delay
                    if (tw) {
                        roomWeight *= 0.28f;
                    }
                    float reflection = delayedProgram * roomGain * en;
                    if (config.naturalTuning && tw) reflection *= 0.45f;
                    dsp.wallEcho.process(reflection, wallLR);
                    wallL += wallLR[0];
                    wallR += wallLR[1];
                    // A separated source excites this room through its measured partition.
                    // Keep some lateral/diffracted energy even with a blocked direct path.
                    float roomProgram = delayedProgram;
                    if (wallMix > 0.001f) {
                        float filtered = dsp.roomTransmission.process(delayedProgram);
                        roomProgram += wallMix * (1f - midTx) * (filtered - roomProgram);
                    }
                    roomWeightedSum += roomProgram * roomWeight;
                    roomWeightAbs += Math.abs(roomWeight);
                    roomWeightSq += roomWeight * roomWeight;

                    // slap 是可辨认的瞬态副本：遮挡时跟随实测墙体穿透，避免鼓点副本压过直达。
                    float slapWeight = roomWeight * RoomFieldModel.slapOcclusionCoupling(
                            wallMix, lowTx, midTx);
                    slapWeightedSum += roomProgram * slapWeight;
                    slapWeightAbs += Math.abs(slapWeight);
                    slapWeightSq += slapWeight * slapWeight;
                } else {
                    dsp.wallDiffuseSmooth.process(dsp.targetWallDiffuseScale);
                    dsp.gainLSmooth.process(1f);
                    dsp.gainRSmooth.process(1f);
                    dsp.itdSmooth.process(0f);
                    dsp.itdDelayL.setDelaySamples(1f);
                    dsp.itdDelayR.setDelaySamples(1f);
                    dsp.itdDelayL.process(0f);
                    dsp.itdDelayR.process(0f);
                    lfeMono += softVoiceGuard(delayed);
                    float coupling = dsp.wallDiffuseSmooth.get();
                    subRoom += delayedProgram * dsp.roomGainSmooth.process(dsp.targetRoomGain * active)
                            * en * (1f + wallMix * (coupling-1f)) * field * 0.23f;
                }
            }

            float dryMono = RoomFieldModel.powerNormalizedSum(
                    roomWeightedSum, roomWeightAbs, roomWeightSq);
            float slapMono = RoomFieldModel.powerNormalizedSum(
                    slapWeightedSum, slapWeightAbs, slapWeightSq);

            // —— 软件混响：先 HF 架 + 空气，再 early / slap / FDN ——
            // 镲片/齿音后的「亮闪」= 离散 delay 保留了 5–8k 瞬态，不是单靠 depth
            float lfe = config.naturalTuning ? lfeMono : lfeBusLimiter.processLegacy(lfeMono);
            float wetShelved = wetHfShelf.process(dryMono);
            float wetIn = wetAirLp.process(wetShelved);
            wetMono[i] = wetIn;
            roomExcitationEnergy += wetIn * (double) wetIn;

            // early：更暗、更弱 — 短 delay 对 sibilance 同样像「第二条嘶」
            float eL = 0, eR = 0, slapL = 0, slapR = 0, scatteredWall = 0;
            if (!measured) {
                float earlyIn = earlyLp.process(wetShelved);
                directionalEarly.process(earlyIn, earlyLR);
                eL = (earlyTapL.process(earlyIn) * diffuseEarly + earlyLR[0]) * earlyG;
                eR = (earlyTapR.process(earlyIn) * diffuseEarly * 1.04f + earlyLR[1]) * earlyG;

                // slap：入线已多极点 + 内部再砍；总线只给「墙体感」
                float slapShelved = slapHfShelf.process(slapMono);
                float slapIn = slapPreLp.process(slapShelved);
                slapEcho.process(slapIn, slapLR);
                slapL = slapLR[0] * slapMix;
                slapR = slapLR[1] * slapMix;
                slapEnergy += 0.5 * (slapL * (double) slapL + slapR * (double) slapR);

                // 远墙层有自己的渐暗滤波，不能再串 slap 预低通，否则会形成 6/8 极过度滤波。
                distantWalls.process(wetShelved, distantWallLR);

                // Discrete slap keeps its own dark chain. The diffuse field retains mid/high energy at
                // onset, with frequency-dependent losses taking effect on each feedback traversal.
                scatteredWall = measuredCoverage * 0.15f * (distantWallLR[0] + distantWallLR[1]);
            }
            float diffuse = wetIn + field * 0.67f * (dryMono - wetIn) + subRoom + scatteredWall;
            fdn.process(config.naturalTuning ? roomBassCut.process(diffuse) : diffuse, reverbLR);
            // 晚混响主体：FDN 内部已做体积稀释，输出端只补长 RT 大空间的可闻包围感
            float wL = reverbLR[0] * fdnBoost;
            float wR = reverbLR[1] * fdnBoost;

            mainBusLimiter.process(sumL, sumR, linkedTmp);
            if (config.naturalTuning) {
                // No new programme after dropout. Bridge the last sample for 3 ms without gating the room tail.
                boolean gap = !hasSample;
                if (missingInput != gap) {
                    heldL = previousDirectL;
                    heldR = previousDirectR;
                    missingInput = gap;
                    continuity = 1f;
                }
                if (continuity > 0f) {
                    float a = continuity;
                    linkedTmp[0] = (linkedTmp[0] + lfe) * (1f-a) + heldL * a;
                    linkedTmp[1] = (linkedTmp[1] + lfe) * (1f-a) + heldR * a;
                    lfe = 0f;
                    continuity = Math.max(0f, continuity - 1f / (0.003f * sampleRate));
                }
                previousDirectL = linkedTmp[0] + lfe;
                previousDirectR = linkedTmp[1] + lfe;
            }
            directEnergy += 0.5 * (linkedTmp[0] * (double) linkedTmp[0]
                    + linkedTmp[1] * (double) linkedTmp[1]);
            lateRoomL[i] = distantWallLR[0] * distantWallMix + wL;
            lateRoomR[i] = distantWallLR[1] * distantWallMix + wR;
            lateRoomEnergy += 0.5 * (lateRoomL[i] * (double) lateRoomL[i]
                    + lateRoomR[i] * (double) lateRoomR[i]);
            mixL[i] = linkedTmp[0] + lfe + eL + slapL + wallL;
            mixR[i] = linkedTmp[1] + lfe + eR + slapR + wallR;
        }

        lastDirectRms = (float) Math.sqrt(directEnergy / Math.max(1, safeFrames));
        lastRoomExcitationRms = (float) Math.sqrt(roomExcitationEnergy / Math.max(1, safeFrames));
        lastLateRoomRms = (float) Math.sqrt(lateRoomEnergy / Math.max(1, safeFrames));
        lastSlapRms = (float) Math.sqrt(slapEnergy / Math.max(1, safeFrames));
        lastRoomPresenceGain = 1f;
        if (!measured) {
            float presenceTarget = RoomFieldModel.latePresenceRatio(room);
            lastRoomPresenceGain = roomPresence.update(
                    lastDirectRms, lastLateRoomRms, presenceTarget, safeFrames, sampleRate);

            // In a large enclosure the room transfer should also hold during gaps between notes.
            // Reduce the old level-follower's programme-dependent change to the decay envelope.
            lastRoomPresenceGain += field * (1.15f - lastRoomPresenceGain);
        }
        for (int i = 0; i < safeFrames; i++) {
            mixL[i] += lateRoomL[i] * lastRoomPresenceGain;
            mixR[i] += lateRoomR[i] * lastRoomPresenceGain;
            wetMono[i] *= measured ? lastWetSmoothed : Math.max(0.08f, lastWetSmoothed);
        }
    }

    public float[] dryL() {
        return mixL;
    }

    public float[] dryR() {
        return mixR;
    }

    public float[] wetSend() {
        return wetMono;
    }

    private int findFreeVoiceSlot() {
        // 次选：无键
        for (int v = 0; v < MAX_VOICES; v++) {
            if (voiceKeys[v] == null) {
                return v;
            }
        }
        return -1;
    }

    private void applyRoom(RoomEstimate room, int frames) {
        if (room == null || !room.valid) {
            outdoorDry = false;
            return;
        }
        outdoorDry = RoomSemantics.isOutdoorDry(room);
        lastRoomSnapshot = room;
        int n = Math.max(1, frames);

        boolean measured = config.naturalTuning && room.tracedEnergy;
        if (measured && !roomInitialized) {
            hfSmooth.reset(room.hfGain);
            wetSmooth.reset(config.wetMixCap * room.lateRefGain);
            rtSmooth.reset(room.rt60);
            earlyDelaySmooth.reset(room.lateRefDelaySec);
        }
        roomInitialized = true;
        fdn.useMeasuredDecay(measured);
        if (measured) {
            float high = hfSmooth.processBlock(room.hfGain, n);
            wetAirLp.setCutoff(sampleRate, 1600f + 5500f * high);
            wetHfShelf.setHighshelf(sampleRate, Math.min(4000f, sampleRate * 0.4f), 0.75f, -9f * (1f - high));
            lastWetSmoothed = wetSmooth.processBlock(config.wetMixCap * room.lateRefGain, n);
            lastDiscreteReflectionDepth = room.earlyRefGain;
            float pre = earlyDelaySmooth.processBlock(room.lateRefDelaySec, n);
            fdn.setTracedTreble(room.lateTrebleSurvival);
            fdn.setRoomParams(rtSmooth.processBlock(room.rt60, n), lastWetSmoothed, pre,
                    room.density, room.diffusion, high, room.meanFreePath);
            return;
        }
        float dryN = RoomSemantics.outdoorDryness(room);
        // 软件混响路径：湿比略抬，保证洞内尾巴可闻
        float wetTarget = RoomSemantics.wetTarget(room, config.wetMixCap);
        wetTarget = Math.min(0.95f, wetTarget * (1.12f - 0.25f * dryN));
        if (!outdoorDry && RoomSemantics.enclosure(room) > 0.35f) {
            wetTarget = Math.max(wetTarget, 0.42f * (1f - 0.55f * dryN));
        }

        float echoDepthT = RoomSemantics.echoDepthTarget(room);
        echoDepthT = RoomSemantics.limitDiscreteReflectionDepth(room, echoDepthT);
        // 块级时间常数：按本缓冲帧数推进，而不是误当成 1 sample
        float ed = RoomSemantics.limitDiscreteReflectionDepth(
                room, echoDepthSmooth.processBlock(echoDepthT, n));
        lastDiscreteReflectionDepth = ed;

        float mfpSm = mfpSmooth.processBlock(Math.max(1f, room.meanFreePath), n);
        float densSm = densSmooth.processBlock(MathHelper.clamp(room.density, 0f, 1f), n);
        float hfRaw = room.hfGain > 0.01f ? MathHelper.clamp(room.hfGain, 0.08f, 1.2f) : 0.85f;
        float hf = hfSmooth.processBlock(hfRaw, n);

        // 湿声空气截止：hfGain 低 / 洞大 → 更暗；多极点后整体可略抬截止仍暗
        float airHz = 2200f + 2400f * hf;
        airHz = MathHelper.clamp(airHz, 1800f, 4800f);
        if (mfpSm > 18f) {
            airHz *= 0.88f;
        }
        float airSmoothed = wetAirHzSmooth.processBlock(airHz, n);
        wetAirLp.setCutoff(sampleRate, airSmoothed);
        // early / slap 比 FDN 更暗：离散路径的「亮拷贝」最刺耳
        earlyLp.setCutoff(sampleRate, Math.max(900f, airSmoothed * 0.48f));
        slapPreLp.setCutoff(sampleRate, Math.max(800f, airSmoothed * 0.38f));
        // 洞越大，齿音区 shelf 压得越狠（空气吸收 + 壁面散射）
        float shelfDb = -8.5f - 4.5f * MathHelper.clamp((mfpSm - 8f) / 30f, 0f, 1f);
        wetHfShelf.setHighshelf(sampleRate, 4000f, 0.75f, shelfDb);
        slapHfShelf.setHighshelf(sampleRate, 4000f, 0.75f, shelfDb);
        slapEcho.setAirDarken(airSmoothed);
        distantWalls.setAirDarken(airSmoothed);

        float earlyRef = RoomSemantics.earlyReflectionTarget(room);
        earlyGainSmooth.processBlock(earlyRef, n);

        float echoTimeT = room.echoTime > 0.015f ? room.echoTime
                : MathHelper.clamp(mfpSm / 340f * 1.1f, 0.020f, 0.22f);
        float echoTime = echoTimeSmooth.processBlock(echoTimeT, n);
        slapEcho.setParams(echoTime, ed);
        float distantDepth = distantWallDepthSmooth.processBlock(
                RoomSemantics.distantWallDepthTarget(room), n);
        distantWalls.setParams(echoTime, distantDepth, room.rt60);

        float earlyDelaySecT = room.earlyRefDelaySec > 0.001f
                ? room.earlyRefDelaySec
                : MathHelper.clamp(mfpSm / 340f * 0.35f, 0.008f, 0.06f);
        float earlyDelaySec = earlyDelaySmooth.processBlock(earlyDelaySecT, n);
        float earlyDelaySamps = Math.max(48f, Math.min(sampleRate * 0.14f, earlyDelaySec * sampleRate));
        earlyDelaySamps *= (1f - 0.40f * dryN);
        earlyTapL.setDelaySamples(Math.max(40f, earlyDelaySamps));
        earlyTapR.setDelaySamples(Math.max(44f, earlyDelaySamps * 1.12f));

        float wet = wetSmooth.processBlock(wetTarget, n);
        lastWetSmoothed = wet;

        float pre = Math.max(0.006f, Math.min(0.16f, earlyDelaySec * 0.85f));
        float rtUse = Math.max(0.40f, room.rt60 * (1f - 0.40f * dryN));
        // 洞内 RT 下限：中小洞保证尾巴可闻；巨型洞不再线性顶到 2.6s+ 再叠追踪 RT
        if (!outdoorDry && RoomSemantics.hitDensity(room) > 0.3f) {
            float mfpFloor = Math.min(28f, mfpSm);
            float rtFloor = 1.05f + 0.028f * mfpFloor;
            if (mfpSm > 22f) {
                float mega = MathHelper.clamp((mfpSm - 22f) / 38f, 0f, 1f);
                rtFloor = Math.min(rtFloor, 1.55f + 0.55f * (1f - mega));
            }
            rtUse = Math.max(rtUse, rtFloor);
        }
        // 硬顶：软件 FDN 超过 ~6.5s 对音乐几乎只有嗡鸣收益
        rtUse = Math.min(rtUse, 6.8f);
        rtUse = rtSmooth.processBlock(rtUse, n);

        // 每缓冲只更新目标；FDN 内部逐样本平滑，且永不因尺寸清零延迟线
        fdn.setTracedTreble(room.lateTrebleSurvival);
        fdn.setRoomParams(
                rtUse,
                wet,
                pre,
                densSm,
                room.diffusion,
                hf,
                mfpSm);
    }

    /** HUD / 调试：最近一次应用的房间与湿比。 */
    public RoomEstimate debugRoom() {
        return lastRoomSnapshot;
    }

    public float debugWet() {
        return lastWetSmoothed;
    }

    public float debugDiscreteReflectionDepth() {
        return lastDiscreteReflectionDepth;
    }

    public float debugDirectRms() {
        return lastDirectRms;
    }

    public float debugRoomExcitationRms() {
        return lastRoomExcitationRms;
    }

    public float debugLateRoomRms() {
        return lastLateRoomRms;
    }

    public float debugRoomPresenceGain() {
        return lastRoomPresenceGain;
    }

    public float debugSlapRms() {
        return lastSlapRms;
    }

    public boolean debugOutdoorDry() {
        return outdoorDry;
    }

    /**
     * 同角色多只轻度共享。幂 0.28 很软：2 只≈0.82，4 只≈0.68，且不低于 0.72。
     * 不同角色互不影响。
     */
    private static float sameRoleNorm(int count) {
        if (count <= 1) {
            return 1f;
        }
        return Math.max(0.72f, 1f / (float) Math.pow(count, 0.28));
    }

    /** 单声部峰值护栏（正常响度不动，只收极端冲刺）。 */
    private static float softVoiceGuard(float x) {
        if (!Float.isFinite(x)) {
            return 0f;
        }
        float a = Math.abs(x);
        if (a <= 0.92f) {
            return x;
        }
        float sign = x < 0f ? -1f : 1f;
        float t = (a - 0.92f) / 0.45f;
        return sign * (0.92f + 0.07f * (t / (1f + t)));
    }

    private static float finiteClamp(float value, float min, float max, float fallback) {
        return MathHelper.clamp(Float.isFinite(value) ? value : fallback, min, max);
    }

    private static boolean pcmAt(byte[] pcm, int channelsIn, int i, float[] dest) {
        if (pcm == null || dest == null || dest.length < 2) {
            return false;
        }
        if (channelsIn >= 2) {
            int bi = i * 4;
            if (bi + 3 >= pcm.length) {
                return false;
            }
            dest[0] = pcm16(pcm, bi) / 32768f;
            dest[1] = pcm16(pcm, bi + 2) / 32768f;
            return true;
        }
        int bi = i * 2;
        if (bi + 1 >= pcm.length) {
            return false;
        }
        dest[0] = dest[1] = pcm16(pcm, bi) / 32768f;
        return true;
    }

    private static short pcm16(byte[] b, int off) {
        int lo = b[off] & 0xff;
        int hi = b[off + 1];
        return (short) ((hi << 8) | lo);
    }

    private final class VoiceDsp {
        // A 500 ms console setting needs 96,000 samples at 192 kHz, plus
        // FractionalDelay's interpolation margin. Keep existing capacities at
        // ordinary rates and the original ring on the reference PCM path.
        final FractionalDelay delay = new FractionalDelay(config.naturalTuning
                ? Math.max(DELAY_CAP, (int) Math.ceil(Math.min(192000f, sampleRate) * .5f) + 5)
                : DELAY_CAP);
        final SpeakerAlignment alignment = config.naturalTuning ? new SpeakerAlignment(sampleRate, delay) : null;
        FractionalDelay itdDelayL, itdDelayR;

        float align(float input) {
            if (alignment != null) return alignment.process(input);
            // Compatibility path retains the old slew for historical PCM renders.
            delay.setDelaySamples(delaySmooth.process(targetDelaySamples));
            return delay.process(input);
        }

        final OnePoleLowpass roomTransmission = new OnePoleLowpass();
        final OnePoleLowpass headLow = new OnePoleLowpass();
        RoleBandProcessor band = new RoleBandProcessor();
        RoleBandProcessor previousBand;
        int fadeLeft, fadeLength;

        float processBand(float sample, float subBlend, float twBlend) {
            float next = band.process(sample);
            if (fadeLeft == 0) return next;
            previousBand.setCompanionBlend(subBlend, twBlend);
            float old = previousBand.process(sample);
            return next + (old - next) * (fadeLeft-- / (float) fadeLength);
        }
        final SpecularEchoes wallEcho = new SpecularEchoes();
        List<WallReturnSolver.Return> wallPaths = List.of();
        final WallTransmissionFilter wallFilter = new WallTransmissionFilter();

        final OnePoleSmoother gainSmooth = new OnePoleSmoother(0f, 44100f, 35f);
        final OnePoleSmoother roomGainSmooth = new OnePoleSmoother(0f, 44100f, 35f);
        final OnePoleSmoother gainLSmooth = new OnePoleSmoother(1f, 44100f, 45f);
        final OnePoleSmoother gainRSmooth = new OnePoleSmoother(1f, 44100f, 45f);
        final OnePoleSmoother activeSmooth = new OnePoleSmoother(0f, 44100f, 40f);
        final OnePoleSmoother itdSmooth = new OnePoleSmoother(0f, 44100f, 50f);
        final OnePoleSmoother delaySmooth = new OnePoleSmoother(0f, 44100f, 80f);
        final OnePoleSmoother stereoFeedSmooth = new OnePoleSmoother(0f, 44100f, 120f);

        final OnePoleSmoother reverbSendSmooth = new OnePoleSmoother(0.15f, 44100f, 220f);
        final OnePoleSmoother occlusionMixSmooth = new OnePoleSmoother(0f, 44100f, 220f);
        final OnePoleSmoother wallLowSmooth = new OnePoleSmoother(1f, 44100f, 220f);
        final OnePoleSmoother wallMidSmooth = new OnePoleSmoother(1f, 44100f, 220f);
        final OnePoleSmoother occlCutoffSmooth = new OnePoleSmoother(18000f, 44100f, 180f);
        final OnePoleSmoother wallDiffuseSmooth = new OnePoleSmoother(1f, 44100f, 220f);

        RadiatorRole role = RadiatorRole.SURROUND;
        RadiatorRole bandRole = null;
        SoundProfile bandProfile = null;
        SpeakerChannelMode channelMode = SpeakerChannelMode.BOTH;
        Direction facing = Direction.NORTH;

        float targetGain;
        float targetRoomGain;
        float targetGainL = 1f;
        float targetGainR = 1f;
        float topTilt, bottomTilt, cabinetHighGain = 1f;
        float targetActive;
        float targetReverbSend;
        float targetItd;
        float targetDelaySamples;
        float targetOcclCutoff = 18000f;
        float targetWallLowGain = 1f;
        float targetWallMidGain = 1f;
        float targetWallDiffuseScale = 1f;
        boolean targetOccluded;

        float volume01 = 0.8f;
        float profileMul = 1f;
        float range = 32f;
        float targetStereoFeed;
        /** 辐射角增益平滑，避免指向性零点扫过时咔变 */
        float radSmooth = 1f;
        float subHz = 110f;
        float twHz = 2500f;

        void configure(float sr, SoundfieldConfig cfg) {
            int earCapacity = (int)Math.ceil(sr * 0.0007) + 8;
            itdDelayL = new FractionalDelay(earCapacity);
            itdDelayR = new FractionalDelay(earCapacity);
            headLow.setCutoff(sr, 1300f);
            wallEcho.configure(sr);
            subHz = Math.min(cfg.subCrossoverHz, 95f);
            twHz = Math.min(cfg.tweeterHighpassHz, 2200f);
            // Keep level changes gentle while allowing faster head-relative updates.
            gainSmooth.setTau(sr, 200f);
            gainSmooth.setMaxDeltaPerSample(0.00008f);
            roomGainSmooth.setTau(sr, 200f);
            roomGainSmooth.setMaxDeltaPerSample(0.00008f);
            gainLSmooth.setTau(sr, 40f);
            gainLSmooth.setMaxDeltaPerSample(0.00010f);
            gainRSmooth.setTau(sr, 40f);
            gainRSmooth.setMaxDeltaPerSample(0.00010f);
            activeSmooth.setTau(sr, 140f);
            // Follow head turns while bounding the delay-line read speed.
            itdSmooth.setTau(sr, 42f);
            itdSmooth.setMaxDeltaPerSample(0.012f);
            delaySmooth.setTau(sr, 60f);
            delaySmooth.setMaxDeltaPerSample(0.012f);
            stereoFeedSmooth.setTau(sr, 160f);
            stereoFeedSmooth.setMaxDeltaPerSample(0.00010f);
            // 湿送目标每 ~500ms 才更新一次：用更长 τ + 斜率限制抹平阶跃
            reverbSendSmooth.setTau(sr, 420f);
            reverbSendSmooth.setMaxDeltaPerSample(0.00006f);
            occlusionMixSmooth.setTau(sr, 420f);
            occlusionMixSmooth.setMaxDeltaPerSample(0.00008f);
            wallLowSmooth.setTau(sr, 420f);
            wallLowSmooth.setMaxDeltaPerSample(0.00008f);
            wallMidSmooth.setTau(sr, 420f);
            wallMidSmooth.setMaxDeltaPerSample(0.00008f);
            occlCutoffSmooth.setTau(sr, 360f);
            wallDiffuseSmooth.setTau(sr, 420f);
            wallDiffuseSmooth.setMaxDeltaPerSample(0.00006f);

            wallFilter.configure(sr);
            if (cfg.naturalTuning) {
                previousBand = new RoleBandProcessor();
                fadeLength = Math.round(0.025f * sr);
                activeSmooth.setTau(sr, 28f);
                gainSmooth.setTau(sr, 65f);
                roomGainSmooth.setTau(sr, 80f);
            }
            band.configure(sr, RadiatorRole.SURROUND, subHz, twHz, SoundProfile.FULL, cfg.naturalTuning);
            bandRole = RadiatorRole.SURROUND;
            bandProfile = SoundProfile.FULL;
        }

        /** Forget the previous cabinet's filters, sends and programme history. */
        void resetSoft() {
            if (alignment != null) {
                alignment.clear();
                reverbSendSmooth.reset(0.15f);
            } else {
                delay.clear();
            }
            if (itdDelayL != null) itdDelayL.clear();
            headLow.reset();
            roomTransmission.reset();
            wallEcho.clear();
            wallPaths = List.of();
            if (itdDelayR != null) itdDelayR.clear();
            fadeLeft = 0;
            band.reset();
            wallFilter.reset();
            gainSmooth.reset(0f);
            roomGainSmooth.reset(0f);
            activeSmooth.reset(0f);
            itdSmooth.reset(0f);
            gainLSmooth.reset(1f);
            gainRSmooth.reset(1f);
            occlusionMixSmooth.reset(0f);
            wallLowSmooth.reset(1f);
            wallMidSmooth.reset(1f);
            occlCutoffSmooth.reset(18000f);
            wallDiffuseSmooth.reset(1f);
            stereoFeedSmooth.reset(0f);
            targetStereoFeed = 0f;
            radSmooth = 1f;
        }

        void bindSlow(ParameterBank.RadiatorParams p, float sr, SoundfieldConfig cfg, boolean outdoor, boolean traced) {
            RadiatorRole newRole = p.role != null ? p.role : RadiatorRole.SURROUND;
            SoundProfile newProfile = p.profile != null ? p.profile : SoundProfile.FULL;
            if (newRole != role || newRole != bandRole || newProfile != bandProfile) {
                role = newRole;
                bandProfile = newProfile;
                if (cfg.naturalTuning) {
                    RoleBandProcessor spare = previousBand;
                    previousBand = band;
                    band = spare;
                    band.reset();
                    fadeLeft = activeSmooth.get() > 0.01f ? fadeLength : 0;
                }
                band.configure(sr, role, subHz, twHz, newProfile, cfg.naturalTuning);
                bandRole = role;
            }
            channelMode = p.channelMode != null ? p.channelMode : SpeakerChannelMode.BOTH;
            facing = p.facing != null ? p.facing : Direction.NORTH;
            volume01 = Math.max(0f, Math.min(1f, p.volume01));
            profileMul = Math.max(0.35f, p.profileMul);
            range = p.range > 0 ? p.range : 32f;
            wallPaths = p.wallReturns;
            topTilt = p.topTilt;
            bottomTilt = p.bottomTilt;
            targetStereoFeed = Math.max(-1f, Math.min(1f, p.stereoFeed));

            float fixedDelayMs = Math.max(0f, p.fixedDelayMs > 0f ? p.fixedDelayMs : p.delayMs);
            if (alignment != null) alignment.target(fixedDelayMs);
            else targetDelaySamples = fixedDelayMs * 0.001f * sr;

            targetOccluded = p.occluded;
            targetWallLowGain = finiteClamp(p.wallLowGain, 0.08f, 1f, 1f);
            targetWallMidGain = finiteClamp(p.wallMidGain, 0.04f, 1f, 1f);
            targetOcclCutoff = finiteClamp(p.occlusionCutoffHz, 1800f, 18000f, 18000f);
            targetWallDiffuseScale = finiteClamp(p.occludedDiffuseScale, 0.08f, 1f, 1f);

            // 湿送以 ParameterBank 为准（已含 outdoorDryness 缩放），禁止 outdoor 硬置 0
            float send = traced ? finiteClamp(p.reverbSend, 0, 1, 0)
                    : Math.max(0.06f, Math.min(1f, p.reverbSend > 0.02f ? p.reverbSend : 0.55f));
            if (role == RadiatorRole.SUBWOOFER) {
                send *= 0.22f;
            } else if (role == RadiatorRole.LINE_ARRAY) {
                send = Math.min(1f, send * 1.08f);
            }
            // 真开阔再略收一点，但仍保留路径耦合尾巴
            if (outdoor && !cfg.naturalTuning) {
                send = Math.max(0.06f, send * 0.85f);
            }
            if (cfg.naturalTuning) {
                if (newProfile == SoundProfile.VOCAL) send *= 0.82f;
                if (newProfile == SoundProfile.AMBIENT) send = Math.min(1f, send * 1.22f);
            }
            targetReverbSend = send;

        }

        void updateLiveGeometry(ListenerState lis, ParameterBank.RadiatorParams p, float sr, SoundfieldConfig cfg) {
            double toSpkX = p.worldX - lis.x;
            double toSpkY = p.worldY - lis.y;
            double toSpkZ = p.worldZ - lis.z;
            float dist = (float) Math.sqrt(toSpkX * toSpkX + toSpkY * toSpkY + toSpkZ * toSpkZ);
            applyGeometry(dist, toSpkX, toSpkY, toSpkZ, sr);
            setDirection(toSpkX + p.arrivalOffsetX, toSpkY + p.arrivalOffsetY,
                    toSpkZ + p.arrivalOffsetZ, lis.yawDeg, lis.pitchDeg, sr);
        }

        void updateFromSnapshotGeometry(ParameterBank.RadiatorParams p, float sr, SoundfieldConfig cfg) {
            float dist = Math.max(0.1f, p.distance);
            float az = p.azimuthRad;
            float el = p.elevationRad;
            double toSpkX = -Math.sin(az) * Math.cos(el);
            double toSpkY = Math.sin(el);
            double toSpkZ = Math.cos(az) * Math.cos(el);
            applyGeometry(dist, toSpkX, toSpkY, toSpkZ, sr);
            BinauralMapper.map(p.azimuthRad, p.elevationRad, sr, biTmp);
            targetGainL = biTmp[0] * cabinetHighGain;
            targetGainR = biTmp[1] * cabinetHighGain;
            targetItd = biTmp[2];
        }

        private void applyGeometry(
                float dist,
                double toSpkX, double toSpkY, double toSpkZ,
                float sr) {
            dist = Math.max(0.15f, dist);

            float distGain = REF_DIST / (REF_DIST + dist * 0.65f);
            distGain = Math.max(0.22f, Math.min(1.25f, distGain));

            float rangeFade = SpeakerAudibility.rangeGain(dist, range);

            double len = Math.sqrt(toSpkX * toSpkX + toSpkY * toSpkY + toSpkZ * toSpkZ);
            double toSpkUx = 0, toSpkUy = 0, toSpkUz = -1;
            if (len > 1e-8) {
                toSpkUx = toSpkX / len;
                toSpkUy = toSpkY / len;
                toSpkUz = toSpkZ / len;
            }
            float rad = RadiationPattern.gain(role, facing, -toSpkUx, -toSpkUy, -toSpkUz);
            cabinetHighGain = role == RadiatorRole.LINE_ARRAY
                    ? RadiationPattern.arrayHighBand(-toSpkUy, topTilt, bottomTilt) : 1f;
            float radFloor = switch (role) {
                case LINE_ARRAY -> 0.55f;
                case TWEETER -> 0.58f;
                case SURROUND -> 0.72f;
                default -> 0.55f;
            };
            rad = Math.max(radFloor, rad);
            // 指向性慢跟：扫过零点时不再瞬间掉增益
            float radAlpha = 0.08f;
            radSmooth = radSmooth + (rad - radSmooth) * radAlpha;
            rad = radSmooth;

            float volLin = volume01;
            float vol = (float) Math.pow(volLin, 0.85) * profileMul;
            float roleMakeUp = switch (role) {
                case LINE_ARRAY -> 1.12f; // 主扩略抬，避免被环绕盖过
                case SUBWOOFER -> 1.12f;
                case TWEETER -> 1.06f;
                case SURROUND -> 1.0f;
            };
            if (role == RadiatorRole.SUBWOOFER) {
                distGain = REF_DIST / (REF_DIST + dist * 0.45f);
                distGain = Math.max(0.30f, Math.min(1.30f, distGain));
                rad = 1f;
                radSmooth = 1f;
            }
            targetGain = vol * distGain * rad * rangeFade * roleMakeUp;
            // 房间能量由声源功率与路径 send 决定，不继承听者处的直达距离/指向性。
            targetRoomGain = vol * rangeFade * roleMakeUp;
        }

        private void setDirection(double toSpkX, double toSpkY, double toSpkZ, float yawDeg, float pitchDeg, float sr) {
            if (role == RadiatorRole.SUBWOOFER) {
                targetGainL = 1f;
                targetGainR = 1f;
                targetItd = 0f;
            } else {
                float[] azEl = DirectPathSolver.worldToHeadAzEl(toSpkX, toSpkY, toSpkZ, yawDeg, pitchDeg);
                BinauralMapper.map(azEl[0], azEl[1], sr, biTmp);
                targetGainL = biTmp[0] * cabinetHighGain;
                targetGainR = biTmp[1] * cabinetHighGain;
                targetItd = biTmp[2];
            }
        }

        float pickStereoFeed(float l, float r) {
            if (role == RadiatorRole.SUBWOOFER) {
                stereoFeedSmooth.process(0f);
                return (l + r) * 0.5f;
            }
            return switch (channelMode) {
                case LEFT -> {
                    stereoFeedSmooth.process(-1f);
                    yield l;
                }
                case RIGHT -> {
                    stereoFeedSmooth.process(1f);
                    yield r;
                }
                case BOTH -> {
                    float feed = stereoFeedSmooth.process(targetStereoFeed);
                    float wL = 0.5f * (1f - feed);
                    float wR = 0.5f * (1f + feed);
                    yield l * wL + r * wR;
                }
            };
        }

        void feedIdle() {
            if (alignment != null) alignment.process(0f);
            else delay.process(0f);
            roomGainSmooth.process(0f);
            itdDelayL.process(0f);
            itdDelayR.process(0f);
            band.process(0f);
            stereoFeedSmooth.process(targetStereoFeed);
        }
    }
}
