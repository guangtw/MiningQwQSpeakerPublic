package com.example.audio.soundfield.dsp;

import com.example.audio.soundfield.RadiatorRole;
import net.minecraft.util.math.Direction;

/**
 * 辐射方向性：全向 / 心形 / 线阵垂直束控。
 */
public final class RadiationPattern {

    /** Upper-band vertical coverage of the cabinet axes in a curved hang. Angles point downward. */
    public static float arrayHighBand(double verticalToListener, float topTilt, float bottomTilt) {
        double downAngle = Math.toDegrees(Math.asin(Math.clamp(-verticalToListener, -1.0, 1.0)));
        double outside = Math.max(0.0, Math.max(topTilt - downAngle, downAngle - bottomTilt));
        double offset = outside / 26.0;
        return (float)(0.42 + 0.58 / (1.0 + offset * offset));
    }

    private RadiationPattern() {
    }

    /**
     * @param role 角色
     * @param facing 音箱朝向
     * @param toListenerX/Y/Z 从音箱指向听者的单位方向（世界系）
     * @return 方向性增益 0..1+
     */
    public static float gain(
            RadiatorRole role,
            Direction facing,
            double toListenerX,
            double toListenerY,
            double toListenerZ) {
        if (role == null || role == RadiatorRole.SUBWOOFER) {
            return 1f; // omni
        }

        double fx = facing != null ? facing.getOffsetX() : 0;
        double fy = 0;
        double fz = facing != null ? facing.getOffsetZ() : -1;
        double flen = Math.sqrt(fx * fx + fz * fz);
        if (flen < 1e-6) {
            fx = 0;
            fz = -1;
            flen = 1;
        }
        fx /= flen;
        fz /= flen;

        // horizontal forward cos
        double cosH = toListenerX * fx + toListenerZ * fz;
        cosH = Math.max(-1.0, Math.min(1.0, cosH));

        return switch (role) {
            case SUBWOOFER -> 1f;
            case LINE_ARRAY -> {
                // 吊挂线阵：垂直不要收太狠（观众在下方时 elev 大，旧公式几乎无声）
                float card = (float) (0.78 + 0.22 * cosH);
                double elev = toListenerY;
                float vert = (float) Math.pow(Math.max(0.55, 1.0 - Math.abs(elev) * 0.35), 1.05);
                yield Math.max(0.45f, card * vert);
            }
            case TWEETER -> {
                // 宽波束：横移时增益连续，避免贴脸翻到后瓣
                float card = (float) (0.82 + 0.18 * cosH);
                yield Math.max(0.55f, card);
            }
            case SURROUND -> {
                // 近全向：洞穴左右墙环绕横移几乎不跳
                float card = (float) (0.92 + 0.08 * cosH);
                yield Math.max(0.78f, card);
            }
        };
    }
}
