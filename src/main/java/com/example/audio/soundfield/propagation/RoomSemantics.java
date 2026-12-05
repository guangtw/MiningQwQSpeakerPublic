package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.MathHelper;

/**
 * 房间语义冻结点（P1）：所有「是否露天干声 / 封闭度 / 湿比基底」只在此决策，
 * 禁止引擎与渲染器各写一套阈值。
 * <p>
 * 对齐 Channel：
 * <ul>
 *   <li>{@link RoomEstimate#hitDensity} ≈ openSpaceCorrection，越高混响越强</li>
 *   <li>{@link RoomEstimate#openSpace} 仅真开阔提示，不单独硬关混响</li>
 *   <li>大 MFP + 高首跳命中 → 场馆/大洞，应有长 RT 与 echo</li>
 * </ul>
 * <p>
 * 出洞策略（相对旧版 boolean 硬切）：
 * 用 {@link #outdoorDryness} 0..1 连续缩放湿比 / 湿送，真开阔才接近全干；
 * 洞口仍保留可闻泄漏尾巴，避免「一出声场就变实」。
 */
public final class RoomSemantics {
    private RoomSemantics() {
    }

    /**
     * 露天干度 0..1（连续量）。
     * <ul>
     *   <li>0 = 室内/洞内：满湿潜力</li>
     *   <li>0.4–0.7 = 洞口/半开阔：渐干但仍有反射尾巴</li>
     *   <li>≥0.85 = 真开阔：接近干声</li>
     * </ul>
     */
    public static float outdoorDryness(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float hitD = hitDensity(room);
        float open = MathHelper.clamp(room.openSpace, 0f, 1f);
        float rt = Math.max(0f, room.rt60);

        // 开阔抬干：open 0.55→1.0 映射 0→1
        float dOpen = MathHelper.clamp((open - 0.55f) / 0.45f, 0f, 1f);
        // 命中稀少抬干：hit 0.35→0 映射 0→1
        float dHit = MathHelper.clamp((0.35f - hitD) / 0.35f, 0f, 1f);
        // 短 RT 抬干：rt 0.9→0.2 映射 0→1
        float dRt = MathHelper.clamp((0.9f - rt) / 0.7f, 0f, 1f);

        float dryness = dOpen * 0.45f + dHit * 0.40f + dRt * 0.15f;
        // 开阔 + 稀命中 + 短 RT 同时成立 → 真平原，稳定抬到全干区
        if (dOpen > 0.7f && dHit > 0.6f && dRt > 0.5f) {
            dryness = Math.max(dryness, 0.90f);
        }
        // 仍有一定命中密度时，限制干度上限（洞口/崖壁旁）
        if (hitD >= 0.22f) {
            dryness = Math.min(dryness, 0.72f);
        } else if (hitD >= 0.12f) {
            dryness = Math.min(dryness, 0.88f);
        }
        // 长 RT 的大空间即使 open 偏高也不该全干（大洞误杀保护）
        if (rt >= 1.2f && hitD >= 0.18f) {
            dryness = Math.min(dryness, 0.55f);
        }
        return MathHelper.clamp(dryness, 0f, 1f);
    }

    /**
     * 是否接近「全干露天」（HUD / 兼容旧调用）。
     * <b>禁止</b>再用来硬关 wet 总线；湿比请用 {@link #wetTarget} / {@link #outdoorDryness}。
     */
    public static boolean isOutdoorDry(RoomEstimate room) {
        if (room == null || !room.valid) {
            return false;
        }
        return outdoorDryness(room) >= 0.85f && hitDensity(room) < 0.15f && room.rt60 < 0.75f;
    }

    public static float hitDensity(RoomEstimate room) {
        if (room == null) {
            return 0.3f;
        }
        if (room.hitDensity > 0f) {
            return MathHelper.clamp(room.hitDensity, 0f, 1f);
        }
        return MathHelper.clamp(1f - room.openSpace, 0f, 1f);
    }

    /**
     * 封闭/可混响程度 0..1（渲染与 send 共用）。
     */
    public static float enclosure(RoomEstimate room) {
        if (room == null) {
            return 0.5f;
        }
        float hitD = hitDensity(room);
        return MathHelper.clamp(Math.max(hitD, 1f - room.openSpace), 0f, 1f);
    }

    /** RT60 对晚期扩散场的归一支持度。 */
    public static float rtSupport(RoomEstimate room) {
        float rt = room != null && Float.isFinite(room.rt60) ? Math.max(0f, room.rt60) : 0f;
        return smoothstep(0.25f, 2.5f, rt);
    }

    /** 平均自由程对稳定扩散场的归一支持度。 */
    public static float sizeSupport(RoomEstimate room) {
        float mfp = room != null && Float.isFinite(room.meanFreePath)
                ? Math.max(0f, room.meanFreePath) : 0f;
        return smoothstep(2.5f, 18f, mfp);
    }

    /** 回声是否越过短时融合区、能够被听成独立返回。 */
    public static float temporalSeparation(RoomEstimate room) {
        float time = room != null && Float.isFinite(room.echoTime)
                ? Math.max(0f, room.echoTime) : 0f;
        return smoothstep(0.032f, 0.085f, time);
    }

    /** RT 越长，早反射相对晚期扩散场越应退后。 */
    public static float earlyReflectionTarget(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float raw = MathHelper.clamp(room.earlyRefGain, 0f, 2.2f);
        float floor = 0.12f + 0.12f * hitDensity(room);
        float relative = Math.max(raw, floor) * (1f - 0.28f * rtSupport(room));
        return MathHelper.clamp(relative, 0f, 0.75f);
    }

    /**
     * 每音箱湿送相对室内的缩放 0..1（听者越露天越小，但不归零）。
     * 真开阔约 0.10–0.18；洞口约 0.35–0.55；洞内 ≈1。
     */
    public static float reverbSendScale(RoomEstimate room) {
        float d = outdoorDryness(room);
        // dryness=0 → 1.0；dryness=1 → 0.12
        return MathHelper.clamp(1f - 0.88f * d, 0.12f, 1f);
    }

    /**
     * 晚期 FDN 输出增益。
     * <p>
     * FDN 内部已经按体积稀释输入与稳态能量；输出端不应再次随自由程衰减，
     * 否则长 RT 大洞虽有很长尾巴，却会因为尾声电平太低而听起来偏干。
     * 这里只补偿长 RT、长自由程且仍有围护面的扩散场，不影响 early / slap 路径。
     */
    public static float lateReverbOutputGain(RoomEstimate room, float wetAmount) {
        float wet = MathHelper.clamp(wetAmount, 0f, 0.95f);
        float base = 0.98f + 0.65f * wet;
        if (room == null || !room.valid) {
            return base;
        }
        float diffuseField = diffuseFieldSupport(room);
        return MathHelper.clamp(base + 0.42f * diffuseField, 0.98f, 1.95f);
    }

    public static float diffuseFieldSupport(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        return enclosure(room)
                * rtSupport(room)
                * sizeSupport(room)
                * (1f - 0.85f * outdoorDryness(room));
    }

    /**
     * 软件/EAX 共用的湿比目标 0..cap（不含平滑）。
     * 露天只衰减，不硬置 0；真平原可压到很低但仍允许极弱尾巴。
     */
    public static float wetTarget(RoomEstimate room, float wetMixCap) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float hitD = hitDensity(room);
        float lateField = enclosure(room)
                * (0.30f + 0.70f * rtSupport(room))
                * (0.62f + 0.38f * sizeSupport(room));
        float lateEnergy = MathHelper.clamp(room.lateRefGain * 0.12f, 0.03f, 0.18f);
        float earlyEnergy = MathHelper.clamp(room.earlyRefGain * 0.05f, 0f, 0.08f);
        float cap = MathHelper.clamp(wetMixCap, 0.10f, 0.95f);
        float wetTarget = MathHelper.clamp(
                0.16f + 0.70f * lateField + lateEnergy + earlyEnergy,
                0.04f, cap);

        float dryness = outdoorDryness(room);
        float scale = reverbSendScale(room);
        // 洞口：保留可闻泄漏；真开阔：压到很低
        float residualFloor = 0.04f + 0.12f * hitD + 0.05f * MathHelper.clamp(room.rt60 / 2.5f, 0f, 1f);
        residualFloor *= (1f - 0.55f * dryness);
        wetTarget = Math.max(residualFloor, wetTarget * scale);

        if (dryness >= 0.88f && hitD < 0.12f && room.rt60 < 0.60f) {
            // 纯平原：几乎全干，只留极弱气感
            wetTarget = Math.min(wetTarget, 0.055f);
        }
        return MathHelper.clamp(wetTarget, 0f, cap);
    }

    /**
     * 拍击深度目标（大空间抬升；露天渐弱不硬切）。
     */
    public static float echoDepthTarget(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float raw = MathHelper.clamp(room.echoDepth, 0f, 1f);
        float specular = MathHelper.clamp(1f - room.diffusion, 0f, 1f);
        float depth = raw
                * temporalSeparation(room)
                * (0.35f + 0.65f * rtSupport(room))
                * (0.35f + 0.65f * specular)
                * Math.max(0.35f, reverbSendScale(room));
        return limitDiscreteReflectionDepth(room, depth);
    }

    /**
     * 仅供远墙尺度反射层使用的深度。主 slap 继续遵守更低上限；这里保留原始追踪结果中
     * 关于墙距规则性与镜面性的线索，并由 RT、体积、围护面与时间分离共同门控。
     */
    public static float distantWallDepthTarget(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float raw = MathHelper.clamp(room.echoDepth, 0f, 1f);
        float specular = MathHelper.clamp(1f - room.diffusion, 0f, 1f);
        float sizeGate = smoothstep(10f, 24f, room.meanFreePath);
        float timeGate = smoothstep(0.080f, 0.16f, room.echoTime);
        float field = diffuseFieldSupport(room);
        float depth = raw
                * (0.48f + 0.32f * specular)
                * (0.35f + 0.65f * field)
                * sizeGate
                * timeGate
                * Math.max(0.35f, reverbSendScale(room));
        return MathHelper.clamp(depth, 0f, 0.32f);
    }

    /** Caps the discrete wall-return path without changing diffuse wetness. */
    public static float limitDiscreteReflectionDepth(RoomEstimate room, float scaledDepth) {
        if (room == null || !room.valid || !Float.isFinite(room.meanFreePath)
                || !Float.isFinite(scaledDepth)) return 0f;
        float safeDepth = MathHelper.clamp(scaledDepth, 0f, 1f);
        float cap = 0.20f - 0.06f * sizeSupport(room);
        return Math.min(safeDepth, cap);
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float x = MathHelper.clamp(
                (value - edge0) / Math.max(1e-6f, edge1 - edge0), 0f, 1f);
        return x * x * (3f - 2f * x);
    }

    /** 单行调试摘要（HUD / 日志）。 */
    public static String summarize(RoomEstimate room, float wetSmoothed, boolean outdoorDry, String backend) {
        float effectiveDepth = echoDepthTarget(room);
        return summarize(room, wetSmoothed, effectiveDepth, outdoorDry, backend);
    }

    /** 单行调试摘要，同时显示追踪原值与渲染器实际采用的离散反射深度。 */
    public static String summarize(
            RoomEstimate room,
            float wetSmoothed,
            float effectiveReflectionDepth,
            boolean outdoorDry,
            String backend) {
        if (room == null || !room.valid) {
            return "room=invalid backend=" + backend;
        }
        float effective = Float.isFinite(effectiveReflectionDepth)
                ? MathHelper.clamp(effectiveReflectionDepth, 0f, 1f)
                : 0f;
        float distant = distantWallDepthTarget(room);
        return String.format(
                "sf hit=%.2f open=%.2f dryN=%.2f rt=%.2fs mfp=%.1f echo=%.0fms/%.2f->%.2f scale=%.2f early=%.2f late=%.2f wet=%.2f dry=%s be=%s",
                hitDensity(room),
                room.openSpace,
                outdoorDryness(room),
                room.rt60,
                room.meanFreePath,
                room.echoTime * 1000f,
                room.echoDepth,
                effective,
                distant,
                room.earlyRefGain,
                room.lateRefGain,
                wetSmoothed,
                outdoorDry,
                backend != null ? backend : "?");
    }
}
