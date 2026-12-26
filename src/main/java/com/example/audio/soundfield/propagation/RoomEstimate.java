package com.example.audio.soundfield.propagation;

/**
 * 听者中心路径追踪得出的房间声学参数（双缓冲只读快照）。
 * <p>
 * 语义对齐 Channel：
 * <ul>
 *   <li>{@code hitDensity} = Channel 的 openSpaceCorrection（命中密度，越高混响/反射越强）</li>
 *   <li>{@code openSpace} = 真开阔度（首跳 miss），仅作弱提示，不作硬关混响</li>
 *   <li>{@code echoTime}/{@code echoDepth} = 大空间拍击回声（场馆/大洞主听感）</li>
 * </ul>
 */
public final class RoomEstimate {
    public float density = 0.3f;
    public float diffusion = 0.5f;
    public float hfGain = 0.85f;
    public float lateTrebleSurvival = 1f;
    public float rt60 = 1.2f;
    public float earlyRefGain = 0.08f;
    public float earlyRefDelaySec = 0.007f;
    public float lateRefGain = 0.35f;
    public float lateRefDelaySec = 0.02f;
    /** Channel openSpaceCorrection：命中越多越大，乘到 RT60 / 早晚期增益 */
    public float hitDensity = 0.4f;
    /** 真开阔度 0..1（露天高）；大山洞应低 */
    public float openSpace = 0.5f;
    public float echoTime = 0.2f;
    public float echoDepth = 0f;
    /** 平均自由程（格），大洞/场馆显著更大 */
    public float meanFreePath = 8f;
    /** First-bounce return energy and round-trip seconds, indexed by the reflecting face. */
    public final float[] wallEnergy = new float[6];
    public final float[] wallDelaySec = new float[6];
    public double earlyX, earlyY, earlyZ;
    public double lateX, lateY, lateZ;
    public long updatedAtMs;
    /** The natural renderer uses measured reflection energies, without synthesized echo taps. */
    public boolean tracedEnergy;
    public boolean valid;

    public void copyFrom(RoomEstimate o) {
        if (o == null) {
            valid = false;
            return;
        }
        density = o.density;
        diffusion = o.diffusion;
        hfGain = o.hfGain;
        lateTrebleSurvival = o.lateTrebleSurvival;
        rt60 = o.rt60;
        earlyRefGain = o.earlyRefGain;
        earlyRefDelaySec = o.earlyRefDelaySec;
        lateRefGain = o.lateRefGain;
        lateRefDelaySec = o.lateRefDelaySec;
        hitDensity = o.hitDensity;
        openSpace = o.openSpace;
        echoTime = o.echoTime;
        echoDepth = o.echoDepth;
        meanFreePath = o.meanFreePath;
        System.arraycopy(o.wallEnergy, 0, wallEnergy, 0, wallEnergy.length);
        System.arraycopy(o.wallDelaySec, 0, wallDelaySec, 0, wallDelaySec.length);
        earlyX = o.earlyX;
        earlyY = o.earlyY;
        earlyZ = o.earlyZ;
        lateX = o.lateX;
        lateY = o.lateY;
        lateZ = o.lateZ;
        updatedAtMs = o.updatedAtMs;
        tracedEnergy = o.tracedEnergy;
        valid = o.valid;
    }

    /**
     * 向目标房间估计平滑插值（用于 500ms 路径追踪结果衔接，避免湿声硬切）。
     *
     * @param target 最新一次追踪结果
     * @param alpha  0..1，越大越贴目标；通常由时间常数算出 ~0.3–0.6
     */
    public void blendToward(RoomEstimate target, float alpha) {
        if (target == null || !target.valid) {
            return;
        }
        float a = alpha;
        if (!Float.isFinite(a)) {
            a = 1f;
        }
        a = Math.max(0f, Math.min(1f, a));
        if (!valid || a >= 0.999f) {
            copyFrom(target);
            return;
        }
        tracedEnergy = target.tracedEnergy;
        density = lerp(density, target.density, a);
        diffusion = lerp(diffusion, target.diffusion, a);
        hfGain = lerp(hfGain, target.hfGain, a);
        lateTrebleSurvival = lerp(lateTrebleSurvival, target.lateTrebleSurvival, a);
        rt60 = lerp(rt60, target.rt60, a);
        earlyRefGain = lerp(earlyRefGain, target.earlyRefGain, a);
        earlyRefDelaySec = lerp(earlyRefDelaySec, target.earlyRefDelaySec, a);
        lateRefGain = lerp(lateRefGain, target.lateRefGain, a);
        lateRefDelaySec = lerp(lateRefDelaySec, target.lateRefDelaySec, a);
        hitDensity = lerp(hitDensity, target.hitDensity, a);
        openSpace = lerp(openSpace, target.openSpace, a);
        echoTime = lerp(echoTime, target.echoTime, a);
        echoDepth = lerp(echoDepth, target.echoDepth, a);
        meanFreePath = lerp(meanFreePath, target.meanFreePath, a);
        for (int i = 0; i < wallEnergy.length; i++) {
            if (target.wallEnergy[i] > 0f) {
                wallDelaySec[i] = wallEnergy[i] < 0.001f ? target.wallDelaySec[i]
                        : lerp(wallDelaySec[i], target.wallDelaySec[i], a);
            }
            wallEnergy[i] = lerp(wallEnergy[i], target.wallEnergy[i], a);
        }
        earlyX = lerp(earlyX, target.earlyX, a);
        earlyY = lerp(earlyY, target.earlyY, a);
        earlyZ = lerp(earlyZ, target.earlyZ, a);
        lateX = lerp(lateX, target.lateX, a);
        lateY = lerp(lateY, target.lateY, a);
        lateZ = lerp(lateZ, target.lateZ, a);
        updatedAtMs = target.updatedAtMs;
        valid = true;
    }

    private static float lerp(float from, float to, float a) {
        return from + (to - from) * a;
    }

    private static double lerp(double from, double to, float a) {
        return from + (to - from) * a;
    }

    public static RoomEstimate outdoorish() {
        RoomEstimate r = new RoomEstimate();
        r.density = 0.1f;
        r.diffusion = 0.3f;
        r.hfGain = 0.95f;
        r.rt60 = 0.35f;
        r.earlyRefGain = 0.02f;
        r.lateRefGain = 0.08f;
        r.hitDensity = 0.08f;
        r.openSpace = 0.95f;
        r.echoTime = 0.1f;
        r.echoDepth = 0f;
        r.meanFreePath = 48f;
        r.valid = true;
        r.updatedAtMs = System.currentTimeMillis();
        return r;
    }
}
