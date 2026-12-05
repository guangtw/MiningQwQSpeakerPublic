package com.example.client.render;

import com.example.audio.StageAudioResolver;
import com.example.block.WebScreenProjection;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WebScreenVideoProjectionTest {

    @Test
    public void mediaUrlParsingStopsBeforeVideoCropMarker() {
        assertEquals("https://cdn.example/video.m3u8", StageAudioResolver.parseDiscoveredFromTitle(
                "示例 //__MQ__|1:2:3|https://cdn.example/video.m3u8"
                        + " //__MQV__|1:2:3|0.1,0.2,0.9,0.8"));
    }

    @Test
    public void parsesLargestVideoElementCropFromProbeTitle() {
        StageAudioResolver.VideoCrop crop = StageAudioResolver.parseVideoCropFromTitle(
                "示例 //__MQ__|1:2:3|https://cdn.example/video.m3u8"
                        + " //__MQV__|1:2:3|0.100000,0.200000,0.900000,0.800000");

        assertTrue(crop.detected());
        assertEquals(0.1f, crop.u0(), 0.00001f);
        assertEquals(0.2f, crop.v0(), 0.00001f);
        assertEquals(0.9f, crop.u1(), 0.00001f);
        assertEquals(0.8f, crop.v1(), 0.00001f);
    }

    @Test
    public void malformedOrTinyCropFallsBackToWholeBrowser() {
        assertEquals(StageAudioResolver.VideoCrop.fullFrame(),
                StageAudioResolver.parseVideoCropFromTitle("普通标题"));
        assertEquals(StageAudioResolver.VideoCrop.fullFrame(),
                StageAudioResolver.parseVideoCropFromTitle("//__MQV__|0:0:0|0.5,0.5,0.5001,0.5001"));
    }

    @Test
    public void mapsClusterCoverUvInsideDetectedVideoRectangle() {
        StageAudioResolver.VideoCrop crop = new StageAudioResolver.VideoCrop(0.1f, 0.2f, 0.9f, 0.8f, true);

        float[] uv = WebScreenProjection.coverCroppedCellUv(
                1, 1, 0, 0, 16f / 9f, crop);

        // 该矩形本身约为 2.37:1，投到 1:1 屏时应继续做 cover，左右各裁掉一部分。
        assertEquals(0.33125f, uv[0], 0.0001f);
        assertEquals(0.66875f, uv[1], 0.0001f);
        assertEquals(0.8f, uv[2], 0.0001f);
        assertEquals(0.2f, uv[3], 0.0001f);
    }

    @Test
    public void keepsPreviousCropWhenThePageOverwritesTitle() {
        StageAudioResolver.VideoCrop previous = new StageAudioResolver.VideoCrop(0.1f, 0.2f, 0.9f, 0.8f, true);
        assertEquals(previous, StageAudioResolver.mergeDetectedVideoCrop(previous, "哔哩哔哩"));
        assertEquals(previous, StageAudioResolver.mergeDetectedVideoCrop(previous, null));
    }

    @Test
    public void adoptsALaterDetectedVideoRectangle() {
        StageAudioResolver.VideoCrop previous = StageAudioResolver.VideoCrop.fullFrame();
        StageAudioResolver.VideoCrop next = StageAudioResolver.mergeDetectedVideoCrop(previous,
                "示例 //__MQV__|1:2:3|0.200000,0.100000,0.800000,0.900000");
        assertTrue(next.detected());
        assertEquals(0.2f, next.u0(), 0.00001f);
        assertEquals(0.1f, next.v0(), 0.00001f);
        assertEquals(0.8f, next.u1(), 0.00001f);
        assertEquals(0.9f, next.v1(), 0.00001f);
    }

    @Test
    public void keepsEachClusterCellInsideDetectedVideoRectangle() {
        StageAudioResolver.VideoCrop crop = new StageAudioResolver.VideoCrop(0.1f, 0.2f, 0.9f, 0.8f, true);

        float[] bottomLeft = WebScreenProjection.coverCroppedCellUv(
                2, 1, 0, 0, 16f / 9f, crop);
        float[] bottomRight = WebScreenProjection.coverCroppedCellUv(
                2, 1, 1, 0, 16f / 9f, crop);

        assertTrue(bottomLeft[0] >= crop.u0());
        assertTrue(bottomRight[1] <= crop.u1());
        assertEquals(bottomLeft[1], bottomRight[0], 0.0001f);
    }
}
