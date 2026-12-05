package com.example.network;

import com.example.MiningQwQMod;
import com.example.audio.SoundProfile;
import com.example.audio.SpeakerChannelMode;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * 音箱设置更新包 - 服务器通知客户端实时更新音箱参数
 *
 * 职责：
 * 1. 当玩家在 GUI 中修改音箱参数时，服务器发送此包到客户端
 * 2. 客户端收到后立即更新正在播放的音频实例
 * 3. 实现"实时反馈"：修改参数立即听到变化
 *
 * 这是实现实时可调声场的关键网络包。
 */
public record UpdateSpeakerSettingsPacket(
        BlockPos speakerPos, // 音箱位置
        int volume, // 音量 0-100
        float pitch, // 音高调整
        int range, // 有效范围（格）
        String soundProfileName,
        String channelModeName) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "update_speaker_settings");
    public static final CustomPayload.Id<UpdateSpeakerSettingsPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, UpdateSpeakerSettingsPacket> CODEC = PacketCodec.of(
            UpdateSpeakerSettingsPacket::write,
            UpdateSpeakerSettingsPacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(speakerPos);
        buf.writeInt(volume);
        buf.writeFloat(pitch);
        buf.writeInt(range);
        buf.writeString(soundProfileName);
        buf.writeString(channelModeName);
    }

    public static UpdateSpeakerSettingsPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        int volume = buf.readInt();
        float pitch = buf.readFloat();
        int range = buf.readInt();
        String profileName = buf.readString();
        String channelModeName = buf.readString();
        return new UpdateSpeakerSettingsPacket(pos, volume, pitch, range, profileName, channelModeName);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public SoundProfile getSoundProfile() {
        try {
            return SoundProfile.valueOf(soundProfileName);
        } catch (IllegalArgumentException e) {
            return SoundProfile.FULL;
        }
    }

    public SpeakerChannelMode getChannelMode() {
        return SpeakerChannelMode.fromString(channelModeName);
    }

    /**
     * 注册网络包
     */
    public static void register() {
        // 注册 S2C（服务器到客户端）
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);

        // 注意：客户端处理器在 ClientModInitializer 中注册
    }

    /**
     * 发送设置更新到指定玩家
     */
    public static void sendToPlayer(ServerPlayerEntity player, BlockPos speakerPos, int volume, float pitch,
            int range, SoundProfile profile, SpeakerChannelMode channelMode) {
        UpdateSpeakerSettingsPacket packet = new UpdateSpeakerSettingsPacket(speakerPos, volume, pitch, range,
                profile.name(), channelMode != null ? channelMode.name() : SpeakerChannelMode.BOTH.name());
        ServerPlayNetworking.send(player, packet);
    }

    /**
     * 发送设置更新到所有附近玩家
     */
    public static void sendToNearbyPlayers(ServerWorld world, BlockPos centerPos,
            BlockPos speakerPos, int volume, float pitch,
            int range, SoundProfile profile, SpeakerChannelMode channelMode) {
        // 128格范围内的玩家
        double radius = 128.0;
        UpdateSpeakerSettingsPacket packet = new UpdateSpeakerSettingsPacket(
                speakerPos,
                volume,
                pitch,
                range,
                profile.name(),
                channelMode != null ? channelMode.name() : SpeakerChannelMode.BOTH.name());

        for (ServerPlayerEntity player : world.getPlayers()) {
            if (player.squaredDistanceTo(centerPos.getX() + 0.5, centerPos.getY() + 0.5,
                    centerPos.getZ() + 0.5) <= radius * radius) {
                ServerPlayNetworking.send(player, packet);
            }
        }
    }
}
