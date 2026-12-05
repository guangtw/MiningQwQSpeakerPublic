package com.example.audio.soundfield;

import com.example.audio.SoundProfile;
import com.example.audio.SpeakerChannelMode;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * 单个音箱辐射体快照（客户端维护，传播/渲染读取）。
 */
public final class RadiatorState {
    public final BlockPos pos;
    public volatile BlockPos owner;
    public volatile int arrayLayer;
    public volatile double x;
    public volatile double y;
    public volatile double z;
    public volatile RadiatorRole role = RadiatorRole.SURROUND;
    public volatile int volume = 80;
    public volatile int range = 32;
    public volatile int delayMs = 0;
    public volatile SpeakerChannelMode channelMode = SpeakerChannelMode.BOTH;
    public volatile SoundProfile profile = SoundProfile.FULL;
    public volatile Direction facing = Direction.NORTH;
    public volatile boolean active = true;
    public volatile float fade = 0f;

    public RadiatorState(BlockPos pos) {
        this.pos = pos;
        if (pos != null) {
            this.x = pos.getX() + 0.5;
            this.y = pos.getY() + 0.5;
            this.z = pos.getZ() + 0.5;
        }
    }

    boolean canShareArrayVoice(RadiatorState below) {
        return below != null && role == RadiatorRole.LINE_ARRAY && below.role == role
                && owner != null && owner.equals(below.owner) && pos.down().equals(below.pos)
                && facing == below.facing && channelMode == below.channelMode && profile == below.profile
                && volume == below.volume && range == below.range && delayMs == below.delayMs;
    }

    public void updatePose(double x, double y, double z, Direction facing) {
        this.x = x;
        this.y = y;
        this.z = z;
        if (facing != null) {
            this.facing = facing;
        }
    }

    public void updateParams(
            RadiatorRole role,
            int volume,
            int range,
            int delayMs,
            SpeakerChannelMode channelMode,
            SoundProfile profile) {
        if (role != null) {
            this.role = role;
        }
        this.volume = Math.max(0, Math.min(100, volume));
        this.range = Math.max(4, Math.min(96, range));
        this.delayMs = Math.max(0, Math.min(5000, delayMs));
        if (channelMode != null) {
            this.channelMode = channelMode;
        }
        if (profile != null) {
            this.profile = profile;
        }
    }
}
