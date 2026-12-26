package com.example.audio.soundfield.propagation;

/**
 * 单辐射体直达/虚源到达参数（500ms 缓存级）。
 * <p>
 * 字段单位（冻结）：
 * <ul>
 *   <li>{@code directGain} 线性增益 0..1+</li>
 *   <li>{@code wallThickness} 遮挡等效厚度（格）</li>
 *   <li>{@code directHf} 直达高频保持 0..1</li>
 *   <li>{@code reverbSend} 湿送 0..1（再经角色/数量归一）</li>
 *   <li>{@code distance} 听者到源距离（格）</li>
 *   <li>{@code azimuthRad}/{@code elevationRad} 头相对方位（弧度）</li>
 * </ul>
 */
public final class SourceArrival {
    public float directGain = 1f;
    public float wallThickness = 0f;
    public OcclusionPath occlusionPath = OcclusionPath.clear();
    public float directHf = 1f;
    public float tracedSend;
    public float reverbSend = 0.3f;
    /** 虚源世界坐标（用于方位）。 */
    public double virtualX, virtualY, virtualZ;
    public float distance;
    public float azimuthRad;
    public float elevationRad;
    public long updatedAtMs;
    public boolean valid;

    public void copyFrom(SourceArrival o) {
        if (o == null) {
            valid = false;
            return;
        }
        directGain = o.directGain;
        wallThickness = o.wallThickness;
        occlusionPath = o.occlusionPath != null ? o.occlusionPath : OcclusionPath.clear();
        directHf = o.directHf;
        tracedSend = o.tracedSend;
        reverbSend = o.reverbSend;
        virtualX = o.virtualX;
        virtualY = o.virtualY;
        virtualZ = o.virtualZ;
        distance = o.distance;
        azimuthRad = o.azimuthRad;
        elevationRad = o.elevationRad;
        updatedAtMs = o.updatedAtMs;
        valid = o.valid;
    }
}
