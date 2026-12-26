package com.example.client.render.field;

/** Projected pixels per block, with a dead band around the switch between authored meshes. */
enum CabinetDetail {
    FULL(""), MIDDLE("mid/"), FAR("far/");

    final String prefix;
    CabinetDetail(String prefix) { this.prefix = prefix; }

    static boolean hasDetailLevels(String id) {
        return id.endsWith("_speaker") || id.endsWith("/subwoofer") || id.endsWith("/tweeter")
                || id.endsWith("/mic_stand") || id.endsWith("/mic_receiver") || id.endsWith("/mic_mixer")
                || id.endsWith("/stage_microphone");
    }

    static CabinetDetail select(double focalPixels, double depth, CabinetDetail previous) {
        if (depth <= (previous == FULL ? 3.25 : 3.0)) return FULL;
        if (!(focalPixels > 0) || !Double.isFinite(focalPixels)) return depth > 13 ? FAR : FULL;
        double pixels = focalPixels / depth;
        double farThreshold = previous == null ? 68 : previous == FAR ? 76 : 60;
        if (pixels < farThreshold) return FAR;
        double middleThreshold = previous == null ? 158 : previous == FULL ? 142 : 174;
        return pixels < middleThreshold ? MIDDLE : FULL;
    }
}
