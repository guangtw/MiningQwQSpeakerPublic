package com.example.block;

import com.example.audio.StageAudioResolver.VideoCrop;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;

public class WebScreenHitProjectionTest {
    private static final int WIDTH = 1920;
    private static final int HEIGHT = 1080;

    private static void assertHit(int w, int h, int col, int row, double x, double y,
            VideoCrop crop, double expectedU, double expectedV) {
        float[] uv = WebScreenProjection.coverCroppedCellUv(w, h, col, row, WIDTH / (float) HEIGHT, crop);
        int[] expected = {(int) Math.round(expectedU * (WIDTH - 1)), (int) Math.round(expectedV * (HEIGHT - 1))};
        assertArrayEquals(expected, WebScreenProjection.pixelAt(uv, x, y, WIDTH, HEIGHT));
    }

    @Test
    public void nativePageStartsAtTopAndRowsIncreaseUpward() {
        assertHit(1, 1, 0, 0, .5, .15, null, .5, .85);
        assertHit(2, 2, 0, 1, .5, .15, null, .359375, .425);
        assertHit(2, 2, 1, 0, .5, .85, null, .640625, .575);
    }

    @Test
    public void meetingEdgesPickTheSamePagePixel() {
        assertHit(2, 2, 0, 1, 1, 0, null, .5, .5);
        assertHit(2, 2, 1, 0, 0, 1, null, .5, .5);
    }

    @Test
    public void wideScreenAndDetectedVideoUseTheirVisibleSubrectangles() {
        assertHit(3, 1, 0, 0, .3, .15, null, .1, .5 + .35 * 16 / 27);
        VideoCrop video = new VideoCrop(.2f, .1f, .8f, .6f, true);
        assertHit(2, 2, 0, 1, .5, .15, video, .4296875, .3125);
    }
}
