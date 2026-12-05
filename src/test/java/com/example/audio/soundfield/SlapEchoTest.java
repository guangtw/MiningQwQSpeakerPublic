package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.SlapEcho;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SlapEchoTest {
    @Test
    public void shortRoomTimeProducesPrimaryBeforeSeventyFiveMilliseconds() {
        float sampleRate = 48000f;
        SlapEcho echo = new SlapEcho();
        echo.configure(sampleRate, 0.033f, 0.20f);
        float[] lr = new float[2];
        int first = -1;
        for (int i = 0; i < (int) (sampleRate * 0.075f); i++) {
            echo.process(i == 0 ? 1f : 0f, lr);
            if (first < 0 && Math.max(Math.abs(lr[0]), Math.abs(lr[1])) > 1e-5f) {
                first = i;
            }
        }
        assertTrue("first=" + first,
                first >= (int) (sampleRate * 0.028f)
                        && first < (int) (sampleRate * 0.050f));
    }

    private static final float SAMPLE_RATE = 48_000f;
    private static final float TIME_SEC = 0.080f;

    @Test
    public void impulseHasAudibleClusterWithoutRecursiveArrivals() {
        float[][] response = renderImpulse(3.0f);
        double total = stereoEnergy(response, 0, response[0].length);
        double afterCluster = stereoEnergy(response, sampleAt(2.30f), response[0].length);

        assertTrue("cluster should be audible, energy=" + total, total > 1.0e-4);
        assertTrue("energy after the final independent tap must be negligible, ratio="
                        + afterCluster / total,
                afterCluster < total * 0.005);
    }

    @Test
    public void secondaryReturnsAreQuieterAndStereoDecorrelated() {
        float[][] response = renderImpulse(2.30f);
        int primaryStart = sampleAt(0.92f);
        int primaryEnd = sampleAt(1.10f);
        int secondaryStart = sampleAt(1.28f);
        int secondaryEnd = sampleAt(2.20f);

        double primary = stereoEnergy(response, primaryStart, primaryEnd);
        double secondary = stereoEnergy(response, secondaryStart, secondaryEnd);
        double leftPrimary = channelEnergy(response[0], primaryStart, primaryEnd);
        double rightPrimary = channelEnergy(response[1], primaryStart, primaryEnd);
        double leftSecondary = channelEnergy(response[0], secondaryStart, secondaryEnd);
        double rightSecondary = channelEnergy(response[1], secondaryStart, secondaryEnd);
        double correlation = normalizedCorrelation(
                response[0], response[1], secondaryStart, secondaryEnd,
                leftSecondary, rightSecondary);

        assertTrue("secondary returns must stay behind the primary, ratio=" + secondary / primary,
                secondary < primary * 0.35);
        assertTrue("left secondary must stay behind left primary, primary=" + leftPrimary
                        + " secondary=" + leftSecondary,
                leftSecondary < leftPrimary * 0.35);
        assertTrue("right secondary must stay behind right primary, primary=" + rightPrimary
                        + " secondary=" + rightSecondary,
                rightSecondary < rightPrimary * 0.35);
        assertTrue("left secondary energy must not dominate right, left=" + leftSecondary
                        + " right=" + rightSecondary,
                leftSecondary < rightSecondary * 2.0);
        assertTrue("right secondary energy must not dominate left, left=" + leftSecondary
                        + " right=" + rightSecondary,
                rightSecondary < leftSecondary * 2.0);
        assertTrue("later returns should be stereo decorrelated, correlation=" + correlation,
                Math.abs(correlation) < 0.35);
    }

    @Test
    public void maximumTimeClusterKeepsDistinctArrivalsAt96Kilohertz() {
        assertDistinctMaximumTimeArrivals(96_000f);
    }

    @Test
    public void maximumTimeClusterKeepsDistinctArrivalsAt192Kilohertz() {
        assertDistinctMaximumTimeArrivals(192_000f);
    }

    @Test
    public void everyWallReturnRejectsSixKilohertzRelativeToFiveHundredHertz() {
        double[] ratios = normalizedHighFrequencyRatios();

        assertTrue("primary HF/LF ratio must be at most -12 dB, ratio=" + ratios[0],
                ratios[0] <= 0.0631);
        assertTrue("secondary A HF/LF ratio must be at most -12 dB, ratio=" + ratios[1],
                ratios[1] <= 0.0631);
        assertTrue("secondary B HF/LF ratio must be at most -12 dB, ratio=" + ratios[2],
                ratios[2] <= 0.0631);
    }

    @Test
    public void normalizedHighFrequencyDampingProgressesAcrossReturns() {
        double[] ratios = normalizedHighFrequencyRatios();

        assertTrue("secondary A must be spectrally darker than primary, primary=" + ratios[0]
                        + " secondaryA=" + ratios[1],
                ratios[0] > ratios[1] + 1.0e-12);
        assertTrue("secondary B must be spectrally darker than secondary A, secondaryA="
                        + ratios[1] + " secondaryB=" + ratios[2],
                ratios[1] > ratios[2] + 1.0e-12);
    }

    @Test
    public void resetClearsEveryDelayAndFilterExactly() {
        SlapEcho echo = configuredEcho();
        float[] out = new float[2];
        for (int i = 0; i < 1024; i++) {
            echo.process((float) Math.sin(i * 0.17), out);
        }

        echo.reset();
        echo.setParams(TIME_SEC, 1f);
        for (int i = 0; i < sampleAt(2.30f); i++) {
            echo.process(0f, out);
            assertEquals("left residual at sample " + i, 0f, out[0], 0f);
            assertEquals("right residual at sample " + i, 0f, out[1], 0f);
        }
    }

    @Test
    public void nonFiniteInputIsSilentOnFreshState() {
        SlapEcho echo = configuredEcho();
        float[] out = new float[2];
        float[] invalidInputs = {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};

        for (float invalid : invalidInputs) {
            echo.process(invalid, out);
            assertTrue("left output must stay finite for input " + invalid, Float.isFinite(out[0]));
            assertTrue("right output must stay finite for input " + invalid, Float.isFinite(out[1]));
            assertEquals("left output must silence input " + invalid, 0f, out[0], 0f);
            assertEquals("right output must silence input " + invalid, 0f, out[1], 0f);
        }
    }

    @Test
    public void nonFiniteInputCannotPoisonAPrimedTail() {
        SlapEcho echo = configuredEcho();
        SlapEcho control = configuredEcho();
        float[] actual = new float[2];
        float[] expected = new float[2];

        echo.process(1f, actual);
        control.process(1f, expected);
        for (int i = 0; i < 8; i++) {
            echo.process(0f, actual);
            control.process(0f, expected);
        }

        float[] invalidInputs = {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};
        for (float invalid : invalidInputs) {
            echo.process(invalid, actual);
            control.process(0f, expected);
            assertTailSampleMatchesControl(actual, expected, "after input " + invalid);
        }

        for (int i = 0; i < sampleAt(2.30f); i++) {
            echo.process(0f, actual);
            control.process(0f, expected);
            assertTailSampleMatchesControl(actual, expected, "at tail sample " + i);
        }
    }

    private static SlapEcho configuredEcho() {
        return configuredEcho(SAMPLE_RATE, TIME_SEC);
    }

    private static SlapEcho configuredEcho(float sampleRate, float timeSec) {
        SlapEcho echo = new SlapEcho();
        echo.configure(sampleRate, timeSec, 1f);
        echo.setAirDarken(4_000f);
        return echo;
    }

    private static float[][] renderImpulse(float durationInEchoTimes) {
        SlapEcho echo = configuredEcho();
        int samples = sampleAt(durationInEchoTimes);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            echo.process(i == 0 ? 1f : 0f, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static void assertDistinctMaximumTimeArrivals(float sampleRate) {
        float timeSec = 0.30f;
        float[][] response = renderImpulse(sampleRate, timeSec, 2.10f);

        int primaryL = peakIndex(response[0], sampleAt(sampleRate, timeSec, 0.96f),
                sampleAt(sampleRate, timeSec, 1.00f));
        int primaryR = peakIndex(response[1], sampleAt(sampleRate, timeSec, 1.00f),
                sampleAt(sampleRate, timeSec, 1.04f));
        int secondaryAL = peakIndex(response[0], sampleAt(sampleRate, timeSec, 1.39f),
                sampleAt(sampleRate, timeSec, 1.43f));
        int secondaryAR = peakIndex(response[1], sampleAt(sampleRate, timeSec, 1.51f),
                sampleAt(sampleRate, timeSec, 1.55f));
        int secondaryBR = peakIndex(response[1], sampleAt(sampleRate, timeSec, 1.89f),
                sampleAt(sampleRate, timeSec, 1.93f));
        int secondaryBL = peakIndex(response[0], sampleAt(sampleRate, timeSec, 2.03f),
                sampleAt(sampleRate, timeSec, 2.07f));

        assertPeakNear(response[0], primaryL, sampleAt(sampleRate, timeSec, 0.98f), sampleRate);
        assertPeakNear(response[1], primaryR, sampleAt(sampleRate, timeSec, 1.02f), sampleRate);
        assertPeakNear(response[0], secondaryAL, sampleAt(sampleRate, timeSec, 1.41f), sampleRate);
        assertPeakNear(response[1], secondaryAR, sampleAt(sampleRate, timeSec, 1.53f), sampleRate);
        assertPeakNear(response[1], secondaryBR, sampleAt(sampleRate, timeSec, 1.91f), sampleRate);
        assertPeakNear(response[0], secondaryBL, sampleAt(sampleRate, timeSec, 2.05f), sampleRate);
        assertTrue("arrival order collapsed at " + sampleRate + " Hz",
                primaryL < primaryR && primaryR < secondaryAL && secondaryAL < secondaryAR
                        && secondaryAR < secondaryBR && secondaryBR < secondaryBL);

        double leftEnergy = channelEnergy(response[0], 0, response[0].length);
        double rightEnergy = channelEnergy(response[1], 0, response[1].length);
        double correlation = normalizedCorrelation(response[0], response[1], 0,
                response[0].length, leftEnergy, rightEnergy);
        assertTrue("high-rate cluster should remain decorrelated at " + sampleRate
                        + " Hz, correlation=" + correlation,
                Math.abs(correlation) < 0.10);
    }

    private static float[][] renderImpulse(float sampleRate, float timeSec, float durationInEchoTimes) {
        SlapEcho echo = configuredEcho(sampleRate, timeSec);
        int samples = sampleAt(sampleRate, timeSec, durationInEchoTimes);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            echo.process(i == 0 ? 1f : 0f, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static float[][] renderBurst(float frequencyHz, float durationInEchoTimes) {
        SlapEcho echo = configuredEcho();
        int samples = sampleAt(durationInEchoTimes);
        int burstSamples = Math.round(SAMPLE_RATE * 0.006f);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            float input = 0f;
            if (i < burstSamples) {
                double phase = Math.PI * (i + 0.5) / burstSamples;
                float envelope = (float) (Math.sin(phase) * Math.sin(phase));
                input = envelope * (float) Math.sin(2.0 * Math.PI * frequencyHz * i / SAMPLE_RATE);
            }
            echo.process(input, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static double[] normalizedHighFrequencyRatios() {
        float[][] low = renderBurst(500f, 2.30f);
        float[][] high = renderBurst(6_000f, 2.30f);
        return new double[]{
                windowRatio(high, low, 0.92f, 1.10f),
                windowRatio(high, low, 1.32f, 1.62f),
                windowRatio(high, low, 1.80f, 2.18f)
        };
    }

    private static double windowRatio(float[][] high, float[][] low, float start, float end) {
        double lowEnergy = stereoEnergy(low, sampleAt(start), sampleAt(end));
        assertTrue("500 Hz window should contain reference energy at " + start + "t", lowEnergy > 0.0);
        return stereoEnergy(high, sampleAt(start), sampleAt(end)) / lowEnergy;
    }

    private static int sampleAt(float multipleOfEchoTime) {
        return sampleAt(SAMPLE_RATE, TIME_SEC, multipleOfEchoTime);
    }

    private static int sampleAt(float sampleRate, float timeSec, float multipleOfEchoTime) {
        return Math.round(sampleRate * timeSec * multipleOfEchoTime);
    }

    private static int peakIndex(float[] channel, int start, int end) {
        int peakIndex = Math.max(0, start);
        float peak = 0f;
        for (int i = peakIndex; i < Math.min(channel.length, end); i++) {
            float magnitude = Math.abs(channel[i]);
            if (magnitude > peak) {
                peak = magnitude;
                peakIndex = i;
            }
        }
        return peakIndex;
    }

    private static void assertPeakNear(float[] channel, int actual, int expected, float sampleRate) {
        assertTrue("expected audible arrival near sample " + expected + " but peak was " + actual,
                Math.abs(channel[actual]) > 1.0e-6f);
        assertTrue("arrival peak moved too far from requested delay: expected=" + expected
                        + " actual=" + actual,
                actual >= expected && actual - expected < Math.round(sampleRate * 0.005f));
    }

    private static double stereoEnergy(float[][] response, int start, int end) {
        return channelEnergy(response[0], start, end) + channelEnergy(response[1], start, end);
    }

    private static double channelEnergy(float[] channel, int start, int end) {
        double sum = 0.0;
        for (int i = Math.max(0, start); i < Math.min(channel.length, end); i++) {
            sum += channel[i] * channel[i];
        }
        return sum;
    }

    private static double normalizedCorrelation(
            float[] left, float[] right, int start, int end, double leftEnergy, double rightEnergy) {
        double cross = 0.0;
        for (int i = Math.max(0, start); i < Math.min(left.length, end); i++) {
            cross += left[i] * right[i];
        }
        return cross / Math.sqrt(leftEnergy * rightEnergy);
    }

    private static void assertTailSampleMatchesControl(
            float[] actual, float[] expected, String position) {
        assertTrue("left tail must remain finite " + position, Float.isFinite(actual[0]));
        assertTrue("right tail must remain finite " + position, Float.isFinite(actual[1]));
        assertEquals("left tail changed " + position, expected[0], actual[0], 0f);
        assertEquals("right tail changed " + position, expected[1], actual[1], 0f);
    }
}
