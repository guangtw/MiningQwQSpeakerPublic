package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.DistantWallReflections;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class DistantWallReflectionsTest {
    private static final float SAMPLE_RATE = 48_000f;
    private static final float TIME_SEC = 0.178f;

    @Test
    public void suppliedCaveTimingSpansDistantWallsWithBoundedDiffuseBloom() {
        float[][] response = impulse(4.80f);
        int first = firstAudible(response, sampleAt(1.45f), sampleAt(1.85f));
        double total = energy(response, 0, response[0].length);
        double secondWallWindow = energy(response, sampleAt(2.30f), sampleAt(2.80f));
        double bloom = energy(response, sampleAt(2.90f), sampleAt(3.70f));
        double after = energy(response, sampleAt(4.30f), response[0].length);

        assertTrue("first distant arrival=" + first, first >= sampleAt(1.50f));
        assertTrue("cluster energy=" + total, total > 1.0e-5);
        assertTrue("second wall window must remain audible=" + secondWallWindow / total,
                secondWallWindow > total * 0.01);
        assertTrue("delayed wall bloom must remain after the last sparse tap=" + bloom / total,
                bloom > total * 0.002);
        assertTrue("short bloom must not become a long recursive tail=" + after / total,
                after < total * 0.005);
    }

    @Test
    public void diffuseBloomBridgesTheGapBetweenSparseWallPairs() {
        float[][] response = impulse(2.90f);
        double total = energy(response, 0, response[0].length);
        double betweenPairs = energy(response, sampleAt(1.86f), sampleAt(2.28f));

        assertTrue("wall returns remain isolated points instead of a sticky cluster="
                        + betweenPairs / total,
                betweenPairs > total * 0.003);
    }

    @Test
    public void longRtMakesTheDelayedBloomStickLonger() {
        float[][] shortRt = impulse(4.10f, 1.4f);
        float[][] longRt = impulse(4.10f, 4.8f);
        double shortLate = energy(shortRt, sampleAt(3.00f), sampleAt(4.00f));
        double longLate = energy(longRt, sampleAt(3.00f), sampleAt(4.00f));

        assertTrue("long RT should retain more delayed bloom, short=" + shortLate
                        + " long=" + longLate,
                longLate > shortLate * 1.10);
    }

    @Test
    public void distantPairsAreStereoDecorrelatedAndLaterPairIsSubordinate() {
        float[][] response = impulse(2.85f);
        int a0 = sampleAt(1.45f), a1 = sampleAt(1.85f);
        int b0 = sampleAt(2.30f), b1 = sampleAt(2.80f);
        double first = energy(response, a0, a1);
        double second = energy(response, b0, b1);
        double correlation = correlation(response, a0, b1);

        assertTrue("later pair must stay subordinate=" + second / first, second < first * 0.65);
        assertTrue("distant field correlation=" + correlation, Math.abs(correlation) < 0.35);
    }

    @Test
    public void distantWallLayerRejectsSibilantCopies() {
        float[][] low = burst(500f, 2.85f);
        float[][] high = burst(6000f, 2.85f);
        double firstRatio = energy(high, sampleAt(1.45f), sampleAt(1.85f))
                / energy(low, sampleAt(1.45f), sampleAt(1.85f));
        double secondRatio = energy(high, sampleAt(2.30f), sampleAt(2.80f))
                / energy(low, sampleAt(2.30f), sampleAt(2.80f));

        assertTrue("first pair HF ratio=" + firstRatio, firstRatio <= 0.04);
        assertTrue("second pair must be darker=" + secondRatio, secondRatio < firstRatio);
    }

    @Test
    public void firstDistantPairKeepsAudibleTwoKilohertzScaleCue() {
        float[][] low = burst(500f, 2.85f);
        float[][] mid = burst(2_000f, 2.85f);
        double firstRatio = energy(mid, sampleAt(1.45f), sampleAt(1.85f))
                / energy(low, sampleAt(1.45f), sampleAt(1.85f));

        assertTrue("first distant pair is too dark to reveal wall distance=" + firstRatio,
                firstRatio >= 0.01);
        assertTrue("first distant pair must remain darker than a dry copy=" + firstRatio,
                firstRatio <= 0.15);
    }

    @Test
    public void maximumTimeKeepsDistinctDistantWallsAt96And192Kilohertz() {
        assertMaximumTimeDistinct(96_000f);
        assertMaximumTimeDistinct(192_000f);
    }

    private static void assertMaximumTimeDistinct(float sampleRate) {
        DistantWallReflections reflections = new DistantWallReflections();
        reflections.configure(sampleRate, 0.30f, 0.30f);
        reflections.setAirDarken(4_000f);
        int samples = Math.round(sampleRate * 0.30f * 2.80f);
        float[] out = new float[2];
        int firstL = -1, firstR = -1, secondR = -1, secondL = -1;
        for (int i = 0; i < samples; i++) {
            reflections.process(i == 0 ? 1f : 0f, out);
            if (firstL < 0 && i >= Math.round(sampleRate * 0.30f * 1.50f) && Math.abs(out[0]) > 1e-7f) {
                firstL = i;
            }
            if (firstR < 0 && i >= Math.round(sampleRate * 0.30f * 1.68f) && Math.abs(out[1]) > 1e-7f) {
                firstR = i;
            }
            if (secondR < 0 && i >= Math.round(sampleRate * 0.30f * 2.38f) && Math.abs(out[1]) > 1e-7f) {
                secondR = i;
            }
            if (secondL < 0 && i >= Math.round(sampleRate * 0.30f * 2.60f) && Math.abs(out[0]) > 1e-7f) {
                secondL = i;
            }
        }
        assertTrue("distinct order at " + sampleRate + ": " + firstL + "/" + firstR
                        + "/" + secondR + "/" + secondL,
                firstL >= 0 && firstL < firstR && firstR < secondR && secondR < secondL);
    }

    private static DistantWallReflections configured() {
        return configured(3.0f);
    }

    private static DistantWallReflections configured(float rt60Sec) {
        DistantWallReflections reflections = new DistantWallReflections();
        reflections.configure(SAMPLE_RATE, TIME_SEC, 0.30f);
        reflections.setParams(TIME_SEC, 0.30f, rt60Sec);
        reflections.setAirDarken(3_900f);
        return reflections;
    }

    private static float[][] impulse(float duration) {
        DistantWallReflections reflections = configured();
        int samples = sampleAt(duration);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            reflections.process(i == 0 ? 1f : 0f, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static float[][] impulse(float duration, float rt60Sec) {
        DistantWallReflections reflections = configured(rt60Sec);
        int samples = sampleAt(duration);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            reflections.process(i == 0 ? 1f : 0f, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static float[][] burst(float hz, float duration) {
        DistantWallReflections reflections = configured();
        int samples = sampleAt(duration);
        int burstSamples = Math.round(SAMPLE_RATE * 0.006f);
        float[][] response = new float[2][samples];
        float[] out = new float[2];
        for (int i = 0; i < samples; i++) {
            float input = 0f;
            if (i < burstSamples) {
                double phase = Math.PI * (i + 0.5) / burstSamples;
                float envelope = (float) Math.pow(Math.sin(phase), 2);
                input = envelope * (float) Math.sin(2 * Math.PI * hz * i / SAMPLE_RATE);
            }
            reflections.process(input, out);
            response[0][i] = out[0];
            response[1][i] = out[1];
        }
        return response;
    }

    private static int sampleAt(float multiple) {
        return Math.round(SAMPLE_RATE * TIME_SEC * multiple);
    }

    private static int firstAudible(float[][] response, int start, int end) {
        for (int i = start; i < Math.min(end, response[0].length); i++) {
            if (Math.max(Math.abs(response[0][i]), Math.abs(response[1][i])) > 1.0e-6f) return i;
        }
        return -1;
    }

    private static double energy(float[][] response, int start, int end) {
        double sum = 0;
        for (int c = 0; c < 2; c++) {
            for (int i = Math.max(0, start); i < Math.min(end, response[c].length); i++) {
                sum += response[c][i] * response[c][i];
            }
        }
        return sum;
    }

    private static double correlation(float[][] response, int start, int end) {
        double ll = 0, rr = 0, lr = 0;
        for (int i = start; i < Math.min(end, response[0].length); i++) {
            ll += response[0][i] * response[0][i];
            rr += response[1][i] * response[1][i];
            lr += response[0][i] * response[1][i];
        }
        return lr / Math.sqrt(ll * rr);
    }
}
