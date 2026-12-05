package com.example.audio.soundfield.render;

import com.example.audio.soundfield.propagation.WallReturnSolver;
import java.util.List;

import com.example.audio.SoundProfile;
import com.example.audio.soundfield.RadiatorRole;
import com.example.audio.soundfield.propagation.AcousticMaterial;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.SpeakerChannelMode;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * 双缓冲参数：传播线程写，音频线程读。
 */
public final class ParameterBank {

    public static final class RadiatorParams {
        public BlockPos pos;
        public BlockPos owner;
        /** Optional coupled decay for a concert heard through a partition. Frozen on publication. */
        public RoomEstimate coupledRoom;
        /** 世界坐标（音频线程用听者实时位置做几何，避免 500ms 硬跳） */
        public double worldX, worldY, worldZ;
        public boolean active;
        public float volume01;
        public float range;
        public float delayMs;
        public RadiatorRole role = RadiatorRole.SURROUND;
        public SpeakerChannelMode channelMode = SpeakerChannelMode.BOTH;
        public Direction facing = Direction.NORTH;
        public float profileMul = 1f;
        public SoundProfile profile = SoundProfile.FULL;

        /**
         * 慢变量（路径追踪 500ms）：墙/遮挡相关。
         * wallGain ∈ (0,1]；directHf 控制闷音截止。
         * 距离/方位/方向性由渲染器每块实时算。
         */
        public float wallGain = 1f;
        public float directHf = 1f;
        public float reverbSend = 0.25f;
        public float wallThickness;
        public AcousticMaterial.Family wallFamily = AcousticMaterial.Family.NEUTRAL;
        /** 分频墙体传输慢变量；传播线程写、音频线程平滑读取。 */
        public boolean occluded;
        public float wallLowGain = 1f;
        public float wallMidGain = 1f;
        public float occlusionCutoffHz = 18_000f;
        public float occludedDiffuseScale = 1f;
        /** Validated source-to-wall-to-ear paths, frozen at publication. */
        public List<WallReturnSolver.Return> wallReturns = List.of();
        /** Reflected arrival relative to the cabinet. Used for direction only while occluded. */
        public double arrivalOffsetX, arrivalOffsetY, arrivalOffsetZ;
        public float distance = 1f;
        public float azimuthRad;
        public float elevationRad;
        public float radiationGain = 1f;
        public float directGain = 1f;
        /**
         * 固定时间对齐延迟 ms（仅手动 delay + 可选一次对齐）。
         * 禁止把空气传播距离写进连续可变 delay（会多普勒变调）。
         */
        public float fixedDelayMs;
        /** 合并的线阵列层数（≥1）；用于相干增益归一 */
        public int stackCount = 1;
        public float topTilt, bottomTilt;
        /** 是否视为 LFE 通道 */
        public boolean lfe;
        /**
         * 节目声道喂入：-1=纯左，0=中央 mono 混合，+1=纯右。
         * 由舞台摆位相对舞台左右轴决定（世界固定），不随玩家转头改变。
         */
        public float stereoFeed;
    }

    public static final class Snapshot {
        public final RoomEstimate room = new RoomEstimate();
        public RadiatorParams[] radiators = new RadiatorParams[0];
        public long version;
    }

    private final Object lock = new Object();
    private Snapshot published = new Snapshot();
    private long versionCounter;

    public void publish(RoomEstimate room, RadiatorParams[] radiators) {
        Snapshot s = new Snapshot();
        if (room != null) {
            s.room.copyFrom(room);
        } else {
            s.room.copyFrom(RoomEstimate.outdoorish());
        }
        if (radiators != null) {
            s.radiators = radiators;
        } else {
            s.radiators = new RadiatorParams[0];
        }
        synchronized (lock) {
            s.version = ++versionCounter;
            published = s;
        }
    }

    /**
     * 立即从已发布快照中摘掉指定辐射体（拆除方块时调用）。
     * 避免最多等一轮 envUpdate（默认 500ms）仍按「幽灵音箱」满增益混音，
     * 随后与舞台中心/同角色归一一起硬切，造成声像突然贴脸再回正。
     */
    public void dropRadiator(BlockPos pos) {
        if (pos == null) {
            return;
        }
        synchronized (lock) {
            Snapshot old = published;
            RadiatorParams[] prev = old != null ? old.radiators : null;
            if (prev == null || prev.length == 0) {
                return;
            }
            int keep = 0;
            boolean found = false;
            for (RadiatorParams p : prev) {
                if (p == null || p.pos == null) {
                    continue;
                }
                if (pos.equals(p.pos)) {
                    found = true;
                    continue;
                }
                if (p.active) {
                    keep++;
                }
            }
            if (!found) {
                return;
            }
            RadiatorParams[] next = new RadiatorParams[keep];
            int j = 0;
            for (RadiatorParams p : prev) {
                if (p == null || !p.active || p.pos == null || pos.equals(p.pos)) {
                    continue;
                }
                next[j++] = p;
            }
            Snapshot s = new Snapshot();
            if (old.room != null) {
                s.room.copyFrom(old.room);
            } else {
                s.room.copyFrom(RoomEstimate.outdoorish());
            }
            s.radiators = next;
            s.version = ++versionCounter;
            published = s;
        }
    }

    public Snapshot read() {
        synchronized (lock) {
            return published;
        }
    }
}
