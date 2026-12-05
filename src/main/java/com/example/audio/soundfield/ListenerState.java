package com.example.audio.soundfield;

/**
 * 听者姿态（客户端 tick/render 更新，音频线程只读快照）。
 */
public final class ListenerState {
    public volatile double x;
    public volatile double y;
    public volatile double z;
    /** 度：Minecraft yaw（0=南，正为西向旋转）。 */
    public volatile float yawDeg;
    /** 度：pitch（正为下）。 */
    public volatile float pitchDeg;
    public volatile boolean valid;

    public void set(double x, double y, double z, float yawDeg, float pitchDeg) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.yawDeg = yawDeg;
        this.pitchDeg = pitchDeg;
        this.valid = true;
    }

    public void copyFrom(ListenerState o) {
        if (o == null) {
            valid = false;
            return;
        }
        this.x = o.x;
        this.y = o.y;
        this.z = o.z;
        this.yawDeg = o.yawDeg;
        this.pitchDeg = o.pitchDeg;
        this.valid = o.valid;
    }
}
