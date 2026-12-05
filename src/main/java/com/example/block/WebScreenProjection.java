package com.example.block;

import com.example.audio.StageAudioResolver;

/** Browser UVs for rendering and pointing at the same tile. V is ordered bottom, then top. */
public final class WebScreenProjection {
    private WebScreenProjection() {
    }

    /**
     * Cover 裁切：把 16:9（srcAspect）内容映射到 clusterW×clusterH 画布上某一格的 UV。
     * Rinku 纹理 v=0 在顶部；cellY=0 在世界下方。
     */
    private static float[] coverCellUv(int clusterW, int clusterH, int cellX, int cellY, float srcAspect) {
        int w = Math.max(1, clusterW);
        int h = Math.max(1, clusterH);
        float destAspect = w / (float) h;
        float safeSrc = srcAspect > 0.01f ? srcAspect : (16f / 9f);

        float uScale;
        float vScale;
        float uOff;
        float vOff;
        if (safeSrc > destAspect) {
            vScale = 1.0f;
            vOff = 0.0f;
            uScale = destAspect / safeSrc;
            uOff = (1.0f - uScale) * 0.5f;
        } else {
            uScale = 1.0f;
            uOff = 0.0f;
            vScale = safeSrc / destAspect;
            vOff = (1.0f - vScale) * 0.5f;
        }

        float baseU0 = cellX / (float) w;
        float baseU1 = (cellX + 1) / (float) w;
        float destTop = 1.0f - (cellY + 1) / (float) h;
        float destBot = 1.0f - cellY / (float) h;

        float u0 = uOff + baseU0 * uScale;
        float u1 = uOff + baseU1 * uScale;
        float v0 = vOff + destBot * vScale;
        float v1 = vOff + destTop * vScale;
        return new float[] { u0, u1, v0, v1 };
    }

    /**
     * 先在探针识别出的主视频矩形内做 cover，再把局部 UV 映射回完整浏览器纹理。
     * 未识别到视频时等价于 {@link #coverCellUv(int, int, int, int, float)}。
     */
    public static float[] coverCroppedCellUv(int clusterW, int clusterH, int cellX, int cellY,
            float browserAspect, StageAudioResolver.VideoCrop crop) {
        StageAudioResolver.VideoCrop safeCrop = crop != null
                ? crop
                : StageAudioResolver.VideoCrop.fullFrame();
        if (!safeCrop.detected() || safeCrop.width() <= 0.0f || safeCrop.height() <= 0.0f) {
            return coverCellUv(clusterW, clusterH, cellX, cellY, browserAspect);
        }

        float videoAspect = browserAspect * safeCrop.width() / safeCrop.height();
        float[] local = coverCellUv(clusterW, clusterH, cellX, cellY, videoAspect);
        float width = safeCrop.width();
        float height = safeCrop.height();
        return new float[] {
                safeCrop.u0() + local[0] * width,
                safeCrop.u0() + local[1] * width,
                safeCrop.v0() + local[2] * height,
                safeCrop.v0() + local[3] * height
        };
    }

    /** Interpolate between the same four texture edges used to draw this tile. */
    public static int[] pixelAt(float[] uv, double right, double up, int width, int height) {
        return new int[] {
                pixel(uv[0] + right * (uv[1] - uv[0]), width),
                pixel(uv[2] + up * (uv[3] - uv[2]), height)
        };
    }

    private static int pixel(double coordinate, int size) {
        return Math.clamp(Math.round(coordinate * (size - 1)), 0, size - 1);
    }
}
