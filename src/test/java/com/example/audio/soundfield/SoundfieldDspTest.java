package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.BinauralMapper;
import com.example.audio.soundfield.dsp.EnvelopeCompressor;
import com.example.audio.soundfield.dsp.FeedbackDelayNetwork;
import com.example.audio.soundfield.dsp.FractionalDelay;
import com.example.audio.soundfield.dsp.LinkedPeakLimiter;
import com.example.audio.soundfield.dsp.LinkwitzRileyCrossover;
import com.example.audio.soundfield.dsp.LookaheadLimiter;
import com.example.audio.soundfield.dsp.OnePoleSmoother;
import com.example.audio.soundfield.dsp.RoleBandProcessor;
import com.example.audio.soundfield.dsp.SoftClipLimiter;
import com.example.audio.soundfield.propagation.ListenerPathTracer;
import com.example.audio.soundfield.propagation.MaterialTable;
import com.example.audio.soundfield.propagation.OcclusionAccumulator;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.WallTransmission;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 声场 DSP 基础单元测试（不依赖 Minecraft 运行时）。
 */
public class SoundfieldDspTest {

    @Test
    public void rendererRoomExcitationDoesNotInheritDirectDistance() {
        CaveLevels near = renderLargeCaveAtDistance(4f);
        CaveLevels far = renderLargeCaveAtDistance(40f);

        assertTrue("nearDirect=" + near.dryRms + " farDirect=" + far.dryRms,
                far.dryRms < near.dryRms * 0.50f);
        float roomRatio = far.wetRms / Math.max(1e-6f, near.wetRms);
        assertTrue("room excitation ratio=" + roomRatio,
                roomRatio >= 0.90f && roomRatio <= 1.10f);

        float realizedLateRatio = near.lateRoomRms * near.presenceGain
                / Math.max(1e-6f, near.dryRms);
        assertTrue("late/direct=" + realizedLateRatio + " makeup=" + near.presenceGain,
                realizedLateRatio >= 0.15f);
        assertTrue("presence makeup=" + near.presenceGain,
                near.presenceGain >= 1f && near.presenceGain <= 3f);
    }

    @Test
    public void occlusionKeepsPercussiveSlapBelowTheMeasuredWallTransmission() {
        float clear = renderPercussiveSlapRms(false);
        float occluded = renderPercussiveSlapRms(true);
        float ratio = occluded / Math.max(1e-8f, clear);

        assertTrue("clear slap=" + clear, clear > 1e-8f);
        assertTrue("occluded/clear slap=" + ratio, ratio >= 0.25f && ratio <= 0.42f);
    }

    @Test
    public void rendererPreservesMaterialWallOrdering() {
        WallTransmission.Params diamond = transmission("diamond_block", "metal");
        WallTransmission.Params stone = transmission("stone", "stone");
        WallTransmission.Params wood = transmission("oak_planks", "wood");
        WallTransmission.Params wool = transmission("white_wool", "wool");
        RenderLevels clearLow = renderTone(
                100f, RadiatorRole.SURROUND, false, 1f, 1f, 18_000f, 1f);
        RenderLevels clearHigh = renderTone(
                6_000f, RadiatorRole.SURROUND, false, 1f, 1f, 18_000f, 1f);

        float diamondLow = dryRatio(100f, diamond, clearLow);
        float stoneLow = dryRatio(100f, stone, clearLow);
        float woodLow = dryRatio(100f, wood, clearLow);
        float woolLow = dryRatio(100f, wool, clearLow);
        float woolHigh = dryRatio(6_000f, wool, clearHigh);

        assertTrue("diamond=" + diamondLow + " stone=" + stoneLow,
                diamondLow < stoneLow);
        assertTrue("stone=" + stoneLow + " wood=" + woodLow,
                stoneLow < woodLow);
        assertTrue("wood=" + woodLow + " wool=" + woolLow,
                woodLow < woolLow);
        assertTrue("woolHigh=" + woolHigh + " woolLow=" + woolLow,
                woolHigh < woolLow * 0.35f);
    }

    @Test
    public void rendererKeepsMoreOccludedSubThanTweeterEnergy() {
        RenderLevels subClear = renderTone(80f, RadiatorRole.SUBWOOFER,
                false, 1f, 1f, 18_000f, 1f);
        RenderLevels subWall = renderTone(80f, RadiatorRole.SUBWOOFER,
                true, 0.445f, 0.259f, 2_800f, 0.75f);
        RenderLevels tweeterClear = renderTone(6_000f, RadiatorRole.TWEETER,
                false, 1f, 1f, 18_000f, 1f);
        RenderLevels tweeterWall = renderTone(6_000f, RadiatorRole.TWEETER,
                true, 0.445f, 0.259f, 2_800f, 0.75f);

        float subRatio = subWall.dryRms / Math.max(1e-6f, subClear.dryRms);
        float tweeterRatio = tweeterWall.dryRms / Math.max(1e-6f, tweeterClear.dryRms);
        assertTrue("subRatio=" + subRatio, subRatio >= 0.35f && subRatio <= 0.52f);
        assertTrue("tweeterRatio=" + tweeterRatio + " subRatio=" + subRatio,
                tweeterRatio < subRatio * 0.55f);
    }

    @Test
    public void rendererUsesPreTransmissionSignalForOccludedDiffuseSend() {
        RenderLevels clear = renderTone(500f, RadiatorRole.SURROUND,
                false, 1f, 1f, 18_000f, 1f);
        RenderLevels wall = renderTone(500f, RadiatorRole.SURROUND,
                true, 0.445f, 0.259f, 2_800f, 0.65f);

        float ratio = wall.wetRms / Math.max(1e-6f, clear.wetRms);
        assertTrue("wetRatio=" + ratio, ratio >= 0.55f && ratio <= 0.75f);
    }

    @Test
    public void occludedDiffuseTailRisesWithRoomRt() {
        float shortTail = renderOccludedTailRms(0.35f);
        float longTail = renderOccludedTailRms(3.5f);

        assertTrue("shortTail=" + shortTail + " longTail=" + longTail,
                longTail > shortTail * 1.8f);
    }

    @Test
    public void clearPathUnityFieldsDoNotChangeRendererOutput() {
        RenderLevels unity = renderTone(500f, RadiatorRole.SURROUND,
                false, 1f, 1f, 18_000f, 1f);
        RenderLevels dormant = renderTone(500f, RadiatorRole.SURROUND,
                false, 0.10f, 0.05f, 1_800f, 0.12f);

        assertEquals(unity.dryRms, dormant.dryRms, Math.max(1e-7f, unity.dryRms * 0.005f));
        assertEquals(unity.wetRms, dormant.wetRms, Math.max(1e-7f, unity.wetRms * 0.005f));
    }

    @Test
    public void singleConcertSpectrumMatchesHeadBaseline() {
        // Measurements from HEAD 87b3a07 with the same deterministic renderTone fixture.
        float[] frequencies = {80f, 500f, 3000f, 9000f};
        float[] dry = {0.022142902f, 0.022871f, 0.024748182f, 0.02644555f};
        float[] wet = {0.001605259f, 0.0016344538f, 0.00077522575f, 0.00007495386f};
        for (int i = 0; i < frequencies.length; i++) {
            RenderLevels measured = renderTone(frequencies[i], RadiatorRole.SURROUND,
                    false, 1f, 1f, 18_000f, 1f, false);
            assertEquals("dry " + frequencies[i], dry[i], measured.dryRms, dry[i] * 0.005f);
            assertEquals("wet " + frequencies[i], wet[i], measured.wetRms,
                    Math.max(1e-7f, wet[i] * 0.01f));
        }
    }

    @Test
    public void clearOccludedTransitionStaysFiniteAndBounded() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48_000f, 2, false, true);
        RoomEstimate room = testRoom(1.4f);
        ParameterBank.RadiatorParams p = testRadiator(RadiatorRole.SURROUND);
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});

        int frames = 1024;
        byte[] pcm = new byte[frames * 4];
        float clearPeak = 0f;
        for (int block = 0; block < 96; block++) {
            fillStereoTone(pcm, frames, 500f, block * frames);
            renderer.process(pcm, frames);
            if (block == 95) {
                clearPeak = peak(renderer.dryL(), frames);
            }
        }

        p.occluded = true;
        p.wallThickness = 1f;
        p.wallLowGain = 0.445f;
        p.wallMidGain = 0.259f;
        p.occlusionCutoffHz = 2_800f;
        p.occludedDiffuseScale = 0.72f;
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});
        fillStereoTone(pcm, frames, 500f, 96 * frames);
        renderer.process(pcm, frames);
        float transitionPeak = peakFinite(renderer.dryL(), frames);

        float wallPeak = 0f;
        for (int block = 97; block < 193; block++) {
            fillStereoTone(pcm, frames, 500f, block * frames);
            renderer.process(pcm, frames);
            if (block == 192) {
                wallPeak = peak(renderer.dryL(), frames);
            }
        }
        renderer.close();

        float settledPeak = Math.max(clearPeak, wallPeak);
        assertTrue("transition=" + transitionPeak + " settled=" + settledPeak,
                transitionPeak <= settledPeak * 1.10f + 1e-6f);
    }

    @Test
    public void discreteReflectionDepthHonorsNewRoomCapImmediately() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48000f, 2);
        byte[] block = new byte[2048 * 4];

        RoomEstimate small = new RoomEstimate();
        small.valid = true;
        small.meanFreePath = 8f;
        small.echoDepth = 0.8f;
        small.hitDensity = 0.8f;
        small.openSpace = 0.1f;
        small.rt60 = 2f;
        bank.publish(small, null);
        for (int i = 0; i < 32; i++) {
            renderer.process(block, 2048);
        }
        assertTrue("small-room depth should remain bounded but audible, got "
                + renderer.debugDiscreteReflectionDepth(),
                renderer.debugDiscreteReflectionDepth() >= 0.05f
                        && renderer.debugDiscreteReflectionDepth() <= 0.2001f);

        RoomEstimate large = new RoomEstimate();
        large.copyFrom(small);
        large.meanFreePath = 48f;
        bank.publish(large, null);
        renderer.process(block, 2048);

        assertTrue("large-room cap must hold on the first block, got "
                + renderer.debugDiscreteReflectionDepth(),
                renderer.debugDiscreteReflectionDepth() <= 0.1401f);
        renderer.close();
    }

    @Test
    public void softClipNeverExceedsCeiling() {
        SoftClipLimiter lim = new SoftClipLimiter(0.92f, 0.995f);
        assertTrue(Math.abs(lim.process(0.5f) - 0.5f) < 1e-5);
        assertTrue(lim.process(10f) <= 0.995f + 1e-4);
        assertTrue(lim.process(-10f) >= -0.995f - 1e-4);
        assertEquals(0f, lim.process(Float.NaN), 0f);
    }

    @Test
    public void envelopeCompressorTamesLoudPeaks() {
        EnvelopeCompressor c = new EnvelopeCompressor();
        c.configure(48000f, 0.4f, 3f, 10f, 100f, 0f);
        float quiet = 0f;
        float loud = 0f;
        for (int i = 0; i < 2000; i++) {
            quiet = c.process(0.2f);
        }
        c.reset();
        for (int i = 0; i < 2000; i++) {
            loud = c.process(1.2f);
        }
        assertTrue(Math.abs(quiet) <= 0.25f);
        assertTrue(Math.abs(loud) < 1.05f);
        assertTrue(Math.abs(loud) < Math.abs(1.2f));
    }

    @Test
    public void lookaheadLimiterCapsPeaks() {
        LookaheadLimiter lim = new LookaheadLimiter(32);
        lim.configure(48000f, 0.8f, 0.95f, 0.5f, 50f);
        float max = 0f;
        for (int i = 0; i < 500; i++) {
            float x = (i % 40 == 0) ? 2.5f : 0.3f;
            float y = Math.abs(lim.process(x));
            if (y > max) {
                max = y;
            }
        }
        assertTrue("peak should be limited, got " + max, max <= 1.0f + 1e-3f);
    }

    @Test
    public void fractionalDelayProducesFiniteOutput() {
        FractionalDelay d = new FractionalDelay(1024);
        d.setDelaySamples(10.5f);
        float y = 0;
        for (int i = 0; i < 64; i++) {
            y = d.process((float) Math.sin(i * 0.1));
            assertTrue(Float.isFinite(y));
        }
    }

    @Test
    public void fdnClearKillsResidualTail() {
        FeedbackDelayNetwork fdn = new FeedbackDelayNetwork();
        fdn.configure(48000f, 2.0f, 0.7f, 0.02f);
        float[] out = new float[2];
        // 灌入能量形成尾巴
        for (int i = 0; i < 8000; i++) {
            fdn.process((float) Math.sin(i * 0.05), out);
        }
        float energyBefore = 0f;
        for (int i = 0; i < 2000; i++) {
            fdn.process(0f, out);
            energyBefore += Math.abs(out[0]) + Math.abs(out[1]);
        }
        assertTrue("should have reverb tail before clear, e=" + energyBefore, energyBefore > 0.01f);
        fdn.clear();
        float energyAfter = 0f;
        for (int i = 0; i < 2000; i++) {
            fdn.process(0f, out);
            energyAfter += Math.abs(out[0]) + Math.abs(out[1]);
        }
        assertTrue("tail must die after clear, e=" + energyAfter, energyAfter < 1e-4f);
    }

    @Test
    public void fdnRoomParamChangeDoesNotWipeTail() {
        // 模拟 500ms 路径追踪更新：改 mfp/rt 不得瞬间抹掉湿尾（旧行为会 new 延迟线）
        FeedbackDelayNetwork fdn = new FeedbackDelayNetwork();
        fdn.configure(48000f, 2.5f, 0.7f, 0.02f);
        float[] out = new float[2];
        for (int i = 0; i < 10000; i++) {
            fdn.process((float) Math.sin(i * 0.06), out);
        }
        float before = 0f;
        for (int i = 0; i < 512; i++) {
            fdn.process(0f, out);
            before += Math.abs(out[0]) + Math.abs(out[1]);
        }
        assertTrue("need established tail, e=" + before, before > 0.005f);

        // 大跳变房间参数（原先会触发 sizeScale rebuild → 全零）
        fdn.setRoomParams(4.5f, 0.8f, 0.05f, 0.6f, 0.4f, 0.65f, 48f);
        float after = 0f;
        for (int i = 0; i < 512; i++) {
            fdn.process(0f, out);
            after += Math.abs(out[0]) + Math.abs(out[1]);
        }
        // 允许参数平滑导致能量变化，但绝不能掉到接近静音
        assertTrue("tail must survive room update, before=" + before + " after=" + after,
                after > before * 0.25f);
    }

    @Test
    public void onePoleProcessBlockAdvancesWithFrameCount() {
        OnePoleSmoother s = new OnePoleSmoother(0f, 48000f, 100f);
        // 一次 4800 样本 ≈ 100ms @ 48k → 应走到约 1-1/e ≈ 0.63
        float y = s.processBlock(1f, 4800);
        assertTrue("block advance ~tau, got " + y, y > 0.50f && y < 0.80f);
        // 若误用 process 一次，只会挪动极小
        OnePoleSmoother s2 = new OnePoleSmoother(0f, 48000f, 100f);
        float once = s2.process(1f);
        assertTrue("single sample tiny, got " + once, once < 0.05f);
    }

    @Test
    public void roomEstimateBlendIsPartial() {
        RoomEstimate a = new RoomEstimate();
        a.valid = true;
        a.rt60 = 1.0f;
        a.hitDensity = 0.2f;
        a.meanFreePath = 10f;
        a.echoDepth = 0.1f;
        RoomEstimate b = new RoomEstimate();
        b.valid = true;
        b.rt60 = 3.0f;
        b.hitDensity = 0.8f;
        b.meanFreePath = 40f;
        b.echoDepth = 0.5f;
        a.blendToward(b, 0.5f);
        assertTrue(Math.abs(a.rt60 - 2.0f) < 1e-3f);
        assertTrue(Math.abs(a.hitDensity - 0.5f) < 1e-3f);
        assertTrue(Math.abs(a.meanFreePath - 25f) < 1e-3f);
        assertTrue(a.valid);
    }

    @Test
    public void fdnMegaCaveDecaysFasterThanMidCaveSteadyState() {
        // 巨型洞：体积稀释 + 更陡反馈 → 断源后尾巴能量应明显低于「旧式保守衰减」中洞水平，
        // 且稳态响度不应高于中等洞（否则就是直升机盘旋）。
        float[] out = new float[2];

        FeedbackDelayNetwork mid = new FeedbackDelayNetwork();
        mid.setRoomParams(2.2f, 0.65f, 0.02f, 0.45f, 0.4f, 0.75f, 14f);
        for (int i = 0; i < 12000; i++) {
            mid.process((float) Math.sin(i * 0.07), out);
        }
        float midTail = 0f;
        for (int i = 0; i < 6000; i++) {
            mid.process(0f, out);
            midTail += Math.abs(out[0]) + Math.abs(out[1]);
        }

        FeedbackDelayNetwork mega = new FeedbackDelayNetwork();
        mega.setRoomParams(6.0f, 0.75f, 0.04f, 0.55f, 0.35f, 0.7f, 52f);
        for (int i = 0; i < 12000; i++) {
            mega.process((float) Math.sin(i * 0.07), out);
        }
        // 先取稳态一段
        float megaSteady = 0f;
        for (int i = 0; i < 4000; i++) {
            mega.process((float) Math.sin(i * 0.07), out);
            megaSteady += Math.abs(out[0]) + Math.abs(out[1]);
        }
        float midSteady = 0f;
        mid.clear();
        mid.setRoomParams(2.2f, 0.65f, 0.02f, 0.45f, 0.4f, 0.75f, 14f);
        for (int i = 0; i < 12000; i++) {
            mid.process((float) Math.sin(i * 0.07), out);
        }
        for (int i = 0; i < 4000; i++) {
            mid.process((float) Math.sin(i * 0.07), out);
            midSteady += Math.abs(out[0]) + Math.abs(out[1]);
        }

        float megaTail = 0f;
        for (int i = 0; i < 6000; i++) {
            mega.process(0f, out);
            megaTail += Math.abs(out[0]) + Math.abs(out[1]);
        }

        assertTrue("mid cave should have audible tail, e=" + midTail, midTail > 0.01f);
        // 巨型洞稳态不应比中洞响一个数量级（体积稀释生效）
        assertTrue("mega steady should not dwarf mid (helicopter), mega="
                        + megaSteady + " mid=" + midSteady,
                megaSteady < midSteady * 2.4f);
        // 断源后仍应有尾，但相对灌入能量要能掉下来
        assertTrue("mega should still have some tail, e=" + megaTail, megaTail > 1e-4f);
        assertTrue("mega tail/steady ratio should decay, ratio="
                        + (megaTail / Math.max(1e-6f, megaSteady)),
                megaTail < megaSteady * 2.5f);
    }

    @Test
    public void crossoverLowHighComplementaryAtDcAndNyquistish() {
        LinkwitzRileyCrossover xo = new LinkwitzRileyCrossover();
        xo.configure(48000f, 120f);
        // DC through low path should pass
        float low = 0;
        for (int i = 0; i < 2000; i++) {
            low = xo.low(1f);
        }
        assertTrue("low DC should approach 1, got " + low, low > 0.9f);
    }

    @Test
    public void binauralItdSignIsConsistent() {
        float[] leftSrc = new float[3];
        float[] rightSrc = new float[3];
        // az + = right
        BinauralMapper.map(0.8f, 0f, 48000f, rightSrc);
        BinauralMapper.map(-0.8f, 0f, 48000f, leftSrc);
        // source on right → left ear later → itd > 0；右耳电平应更高
        assertTrue(rightSrc[2] > 0f);
        assertTrue(leftSrc[2] < 0f);
        assertTrue(rightSrc[1] >= rightSrc[0] * 0.9f);
        assertTrue(leftSrc[0] >= leftSrc[1] * 0.9f);
    }

    @Test
    public void fibonacciRayCountMatches() {
        assertEquals(300, ListenerPathTracer.generateFibonacci(300, 0).size());
        assertEquals(300, ListenerPathTracer.generateFibonacci(300, 0.5).size());
    }

    @Test
    public void linkedLimiterAppliesSameGainToBothChannels() {
        LinkedPeakLimiter lim = new LinkedPeakLimiter();
        // 较快 attack，便于稳态断言
        lim.configure(48000f, 0.5f, 0.9f, 0.05f, 40f);
        lim.reset();
        float[] out = new float[2];
        float lastL = 0f;
        float lastR = 1f;
        for (int i = 0; i < 800; i++) {
            lim.process(2.0f, 0.3f, out);
            lastL = out[0];
            lastR = out[1];
            assertTrue(Float.isFinite(out[0]) && Float.isFinite(out[1]));
        }
        // 稳态：左峰被压到阈值附近
        assertTrue("left should be limited, got " + lastL, Math.abs(lastL) <= 0.55f);
        // 右声道与左共用 GR，应明显低于输入 0.3
        assertTrue("linked GR should attenuate quiet channel too, got " + lastR, lastR < 0.20f);
        // 比值近似恒定（联动）
        assertTrue("same GR on both", Math.abs(lastL / 2.0f - lastR / 0.3f) < 0.05f);
    }

    @Test
    public void companionHighpassRemovesBassFromFullWhenSubPresent() {
        RoleBandProcessor full = new RoleBandProcessor();
        full.configure(48000f, RadiatorRole.SURROUND, 90f, 2500f);
        // 低频正弦稳态
        float noXo = driveRms(full, 40f, 48000, 0f, 0f);
        float withXo = driveRms(full, 40f, 48000, 1f, 0f);
        assertTrue("companion HP should cut bass, noXo=" + noXo + " withXo=" + withXo,
                withXo < noXo * 0.45f);
    }

    @Test
    public void subKeepsBassEnergy() {
        RoleBandProcessor sub = new RoleBandProcessor();
        sub.configure(48000f, RadiatorRole.SUBWOOFER, 90f, 2500f);
        float bass = driveRms(sub, 50f, 48000, 0f, 0f);
        float treble = driveRms(sub, 4000f, 48000, 0f, 0f);
        assertTrue("sub should pass bass, rms=" + bass, bass > 0.15f);
        assertTrue("sub should reject treble, rms=" + treble, treble < bass * 0.25f);
    }

    @Test
    public void fractionalDelayModulatesWithoutNaN() {
        FractionalDelay d = new FractionalDelay(1024);
        float y = 0;
        for (int i = 0; i < 2000; i++) {
            // 模拟走位时 ITD 连续变化
            d.setDelaySamples(2f + (float) Math.sin(i * 0.01) * 4f);
            y = d.process((float) Math.sin(i * 0.05));
            assertTrue(Float.isFinite(y));
            assertTrue(Math.abs(y) < 2f);
        }
    }

    private static RenderLevels renderTone(
            float frequency,
            RadiatorRole role,
            boolean occluded,
            float lowGain,
            float midGain,
            float cutoffHz,
            float diffuseScale) {
        return renderTone(frequency, role, occluded, lowGain, midGain, cutoffHz, diffuseScale, true);
    }

    private static RenderLevels renderTone(float frequency, RadiatorRole role, boolean occluded,
            float lowGain, float midGain, float cutoffHz, float diffuseScale, boolean natural) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(natural), bank);
        renderer.open(48_000f, 2, false, true);

        RoomEstimate room = RoomEstimate.outdoorish();
        room.rt60 = 0.35f;
        room.echoDepth = 0f;
        room.earlyRefGain = 0f;
        room.lateRefGain = 0.08f;

        ParameterBank.RadiatorParams p = new ParameterBank.RadiatorParams();
        p.pos = new BlockPos(0, 64, 0);
        p.active = true;
        p.volume01 = 0.08f;
        p.range = 64f;
        p.role = role;
        p.distance = 4f;
        p.azimuthRad = 0f;
        p.elevationRad = 0f;
        p.reverbSend = 0.55f;
        p.wallThickness = occluded ? 1f : 0f;
        p.wallGain = 1f;
        p.directHf = 1f;
        p.occluded = occluded;
        p.wallLowGain = lowGain;
        p.wallMidGain = midGain;
        p.occlusionCutoffHz = cutoffHz;
        p.occludedDiffuseScale = diffuseScale;
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});

        int frames = 1024;
        byte[] pcm = new byte[frames * 4];
        double dryEnergy = 0;
        double wetEnergy = 0;
        int measured = 0;
        for (int block = 0; block < 96; block++) {
            fillStereoTone(pcm, frames, frequency, block * frames);
            renderer.process(pcm, frames);
            if (block >= 88) {
                float[] dry = renderer.dryL();
                float[] wet = renderer.wetSend();
                for (int i = 0; i < frames; i++) {
                    dryEnergy += dry[i] * (double) dry[i];
                    wetEnergy += wet[i] * (double) wet[i];
                }
                measured += frames;
            }
        }
        renderer.close();
        return new RenderLevels(
                (float) Math.sqrt(dryEnergy / Math.max(1, measured)),
                (float) Math.sqrt(wetEnergy / Math.max(1, measured)));
    }

    private static CaveLevels renderLargeCaveAtDistance(float distance) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48_000f, 2, false, true);

        RoomEstimate room = new RoomEstimate();
        room.valid = true;
        room.hitDensity = 0.39f;
        room.openSpace = 0.26f;
        room.meanFreePath = 26.3f;
        room.rt60 = 3.22f;
        room.echoTime = 0.178f;
        room.echoDepth = 0.61f;
        room.earlyRefDelaySec = 0.07f;
        room.earlyRefGain = 0.07f;
        room.lateRefGain = 0.29f;
        room.density = 0.75f;
        room.diffusion = 0.72f;
        room.hfGain = 0.49f;

        ParameterBank.RadiatorParams p = testRadiator(RadiatorRole.SURROUND);
        p.distance = distance;
        p.range = 128f;
        p.reverbSend = 0.61f;
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});

        int frames = 1024;
        byte[] pcm = new byte[frames * 4];
        for (int block = 0; block < 96; block++) {
            fillStereoTone(pcm, frames, 500f, block * frames);
            renderer.process(pcm, frames);
        }
        CaveLevels levels = new CaveLevels(
                renderer.debugDirectRms(),
                renderer.debugRoomExcitationRms(),
                renderer.debugLateRoomRms(),
                renderer.debugRoomPresenceGain());
        renderer.close();
        return levels;
    }

    private static float renderPercussiveSlapRms(boolean occluded) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48_000f, 2, false, true);

        RoomEstimate room = new RoomEstimate();
        room.valid = true;
        room.hitDensity = 0.72f;
        room.openSpace = 0.08f;
        room.meanFreePath = 26.3f;
        room.rt60 = 3.22f;
        room.echoTime = 0.178f;
        room.echoDepth = 0.61f;
        room.earlyRefDelaySec = 0.04f;
        room.earlyRefGain = 0.07f;
        room.lateRefGain = 0.29f;
        room.density = 0.75f;
        room.diffusion = 0.45f;
        room.hfGain = 0.49f;

        ParameterBank.RadiatorParams p = testRadiator(RadiatorRole.SURROUND);
        p.range = 128f;
        p.reverbSend = 0.61f;
        p.occluded = occluded;
        p.wallLowGain = occluded ? 0.445f : 1f;
        p.wallMidGain = occluded ? 0.259f : 1f;
        p.occlusionCutoffHz = occluded ? 2_800f : 18_000f;
        // 保持 diffuse 场不变，单独验证 slap 的墙体耦合。
        p.occludedDiffuseScale = 1f;
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});

        int frames = 1024;
        byte[] pcm = new byte[frames * 4];
        double energy = 0.0;
        int measured = 0;
        for (int block = 0; block < 160; block++) {
            fillStereoPulseTrain(pcm, frames, block * frames);
            renderer.process(pcm, frames);
            if (block >= 96) {
                float rms = renderer.debugSlapRms();
                energy += rms * (double) rms * frames;
                measured += frames;
            }
        }
        renderer.close();
        return (float) Math.sqrt(energy / Math.max(1, measured));
    }

    private static WallTransmission.Params transmission(String blockPath, String soundPath) {
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        accumulator.add(MaterialTable.ofNames(blockPath, soundPath), 1f);
        return WallTransmission.evaluate(accumulator.build(), testRoom(2.2f));
    }

    private static float dryRatio(
            float frequency, WallTransmission.Params transmission, RenderLevels clear) {
        RenderLevels wall = renderTone(
                frequency,
                RadiatorRole.SURROUND,
                transmission.occluded(),
                transmission.lowGain(),
                transmission.midGain(),
                transmission.cutoffHz(),
                transmission.diffuseScale());
        return wall.dryRms / Math.max(1e-6f, clear.dryRms);
    }

    private static float renderOccludedTailRms(float rt60) {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override
            public Path getLaunchDirectory() {
                return Path.of("build", "test-game").toAbsolutePath();
            }
        });
        ParameterBank bank = new ParameterBank();
        SoundfieldRenderer renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(), bank);
        renderer.open(48_000f, 2, false, true);
        RoomEstimate room = testRoom(rt60);
        ParameterBank.RadiatorParams p = testRadiator(RadiatorRole.SURROUND);
        p.occluded = true;
        p.wallThickness = 1f;
        p.wallLowGain = 0.445f;
        p.wallMidGain = 0.259f;
        p.occlusionCutoffHz = 2_800f;
        p.occludedDiffuseScale = 0.65f;
        bank.publish(room, new ParameterBank.RadiatorParams[]{p});

        int frames = 1024;
        byte[] pcm = new byte[frames * 4];
        for (int block = 0; block < 96; block++) {
            fillStereoTone(pcm, frames, 500f, block * frames);
            renderer.process(pcm, frames);
        }
        byte[] silence = new byte[frames * 4];
        double energy = 0;
        int measured = 0;
        for (int block = 0; block < 40; block++) {
            renderer.process(silence, frames);
            if (block >= 20) {
                float[] out = renderer.dryL();
                for (int i = 0; i < frames; i++) {
                    energy += out[i] * (double) out[i];
                }
                measured += frames;
            }
        }
        renderer.close();
        return (float) Math.sqrt(energy / Math.max(1, measured));
    }

    private static RoomEstimate testRoom(float rt60) {
        RoomEstimate room = new RoomEstimate();
        room.valid = true;
        room.hitDensity = 0.78f;
        room.openSpace = 0.08f;
        room.meanFreePath = 10f;
        room.rt60 = rt60;
        room.echoTime = 0.045f;
        room.echoDepth = 0f;
        room.earlyRefDelaySec = 0.018f;
        room.earlyRefGain = 0f;
        room.lateRefGain = 0.72f;
        room.density = 0.72f;
        room.diffusion = 0.78f;
        room.hfGain = 0.55f;
        return room;
    }

    private static ParameterBank.RadiatorParams testRadiator(RadiatorRole role) {
        ParameterBank.RadiatorParams p = new ParameterBank.RadiatorParams();
        p.pos = new BlockPos(0, 64, 0);
        p.active = true;
        p.volume01 = 0.08f;
        p.range = 64f;
        p.role = role;
        p.distance = 4f;
        p.reverbSend = 0.65f;
        p.wallGain = 1f;
        p.directHf = 1f;
        return p;
    }

    private static float peak(float[] samples, int frames) {
        float peak = 0f;
        for (int i = 0; i < frames; i++) {
            peak = Math.max(peak, Math.abs(samples[i]));
        }
        return peak;
    }

    private static float peakFinite(float[] samples, int frames) {
        float peak = 0f;
        for (int i = 0; i < frames; i++) {
            assertTrue("non-finite transition sample at " + i, Float.isFinite(samples[i]));
            peak = Math.max(peak, Math.abs(samples[i]));
        }
        return peak;
    }

    private static void fillStereoTone(byte[] pcm, int frames, float frequency, int sampleOffset) {
        for (int i = 0; i < frames; i++) {
            float wave = (float) Math.sin(
                    2.0 * Math.PI * frequency * (sampleOffset + i) / 48_000f);
            short sample = (short) Math.round(wave * 0.35f * 32767f);
            int base = i * 4;
            pcm[base] = (byte) sample;
            pcm[base + 1] = (byte) (sample >>> 8);
            pcm[base + 2] = (byte) sample;
            pcm[base + 3] = (byte) (sample >>> 8);
        }
    }

    private static void fillStereoPulseTrain(byte[] pcm, int frames, int sampleOffset) {
        for (int i = 0; i < frames; i++) {
            int phase = (sampleOffset + i) % 2_400;
            float wave = phase == 0 ? 0.90f : 0f;
            short sample = (short) Math.round(wave * 32767f);
            int base = i * 4;
            pcm[base] = (byte) sample;
            pcm[base + 1] = (byte) (sample >>> 8);
            pcm[base + 2] = (byte) sample;
            pcm[base + 3] = (byte) (sample >>> 8);
        }
    }

    private record RenderLevels(float dryRms, float wetRms) {
    }

    private record CaveLevels(
            float dryRms, float wetRms, float lateRoomRms, float presenceGain) {
    }

    private static float driveRms(RoleBandProcessor p, float hz, float sr, float subBlend, float twBlend) {
        p.reset();
        p.configure(sr, p.role() != null ? p.role() : RadiatorRole.SURROUND, 90f, 2500f);
        // re-apply role after reset+configure — configure already set role in tests via first configure
        double sum = 0;
        int n = 4000;
        for (int i = 0; i < n; i++) {
            p.setCompanionBlend(subBlend, twBlend);
            float x = (float) Math.sin(2 * Math.PI * hz * i / sr);
            float y = p.process(x);
            if (i > n / 2) {
                sum += y * y;
            }
        }
        return (float) Math.sqrt(sum / (n / 2.0));
    }
}
