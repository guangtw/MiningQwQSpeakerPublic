package com.example.network;

import com.example.MiningQwQMod;
import com.example.audio.ConcertAudioManager;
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
 * 音箱播放指令包 - 服务器通知客户端特定音箱开始播放
 *
 * 职责：
 * 1. 服务器向客户端发送特定音箱的播放指令
 * 2. 包含音箱位置、音频源、播放时间、音量、音高等参数
 * 3. 客户端收到后交由 ConcertPlaybackSession + SoundfieldEngine 单管线播放
 *
 * 同一次装配的各音箱共用节目起点。单箱固定延迟在声场中施加一次，
 * 不计入解码或定位时间，避免跳过开头的瞬态。
 */
public record SpeakerPlayPacket(
        BlockPos consolePos, // 控制台位置
        BlockPos speakerPos, // 音箱位置
        String audioSource, // 音频源（如 "netease"）
        String sourceUrl, // 音频URL
        long scheduledStartTime, // 节目调度时间戳，不含单箱固定延迟
        long timelineStartTime, // 曲目时间轴起点（用于偏移追平）
        long packetSentTime, // 服务器发送该包的时间戳（用于本地时间换算）
        int oneWayLatencyCompMs, // 兼容保留字段（客户端改为本地估算补偿）
        long syncEpoch, // 播放会话代号（用于丢弃过期指令）
        int syncGroupSize, // 本次同步批次中的音箱总数
        int volume, // 音量 0-100
        float pitch, // 音高调整
        int range, // 有效范围（格）
        String soundProfileName, // 音效配置名称
        String channelModeName // 声道模式名称
) implements CustomPayload {

    public SpeakerPlayPacket {
        if (!"local".equalsIgnoreCase(audioSource)) sourceUrl = com.example.data.CatalogFields.playback(sourceUrl);
    }

    public static final double DELIVERY_RADIUS = com.example.audio.SpeakerAudibility.DELIVERY_RADIUS;

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "speaker_play");
    public static final CustomPayload.Id<SpeakerPlayPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SpeakerPlayPacket> CODEC = PacketCodec.of(
            SpeakerPlayPacket::write,
            SpeakerPlayPacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeBlockPos(speakerPos);
        buf.writeString(audioSource);
        buf.writeString(sourceUrl);
        buf.writeLong(scheduledStartTime);
        buf.writeLong(timelineStartTime);
        buf.writeLong(packetSentTime);
        buf.writeInt(oneWayLatencyCompMs);
        buf.writeLong(syncEpoch);
        buf.writeInt(syncGroupSize);
        buf.writeInt(volume);
        buf.writeFloat(pitch);
        buf.writeInt(range);
        buf.writeString(soundProfileName);
        buf.writeString(channelModeName);
    }

    public static SpeakerPlayPacket read(PacketByteBuf buf) {
        BlockPos consolePos = buf.readBlockPos();
        BlockPos pos = buf.readBlockPos();
        String source = buf.readString();
        String url = buf.readString();
        long scheduledStartTime = buf.readLong();
        long timelineStartTime = buf.readLong();
        long packetSentTime = buf.readLong();
        int oneWayLatencyCompMs = buf.readInt();
        long syncEpoch = buf.readLong();
        int syncGroupSize = buf.readInt();
        int volume = buf.readInt();
        float pitch = buf.readFloat();
        int range = buf.readInt();
        String profileName = buf.readString();
        String channelModeName = buf.readString();
        return new SpeakerPlayPacket(consolePos, pos, source, url, scheduledStartTime, timelineStartTime,
                packetSentTime,
                oneWayLatencyCompMs,
                syncEpoch,
                syncGroupSize, volume, pitch,
                range,
                profileName,
                channelModeName);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    /**
     * 获取 SoundProfile
     */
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
     * 发送播放指令到所有附近玩家
     */
    public static void sendToNearbyPlayers(ServerWorld world, BlockPos centerPos,
            BlockPos consolePos, BlockPos speakerPos, String audioSource, String sourceUrl,
            long scheduledStartTime, long timelineStartTime,
            long syncEpoch, int syncGroupSize, int volume, float pitch, int range,
            SoundProfile profile, SpeakerChannelMode channelMode) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            if (isWithinDeliveryRadius(player, centerPos)) {
                sendToPlayer(player, consolePos, speakerPos, audioSource, sourceUrl,
                        scheduledStartTime, timelineStartTime, syncEpoch, syncGroupSize,
                        volume, pitch, range, profile, channelMode);
            }
        }
    }

    public static boolean isWithinDeliveryRadius(ServerPlayerEntity player, BlockPos centerPos) {
        return player != null && centerPos != null
                && player.squaredDistanceTo(centerPos.getX() + 0.5, centerPos.getY() + 0.5,
                        centerPos.getZ() + 0.5) <= DELIVERY_RADIUS * DELIVERY_RADIUS;
    }

    /** 向热加入玩家单独补发一只音箱的当前播放指令。 */
    public static void sendToPlayer(ServerPlayerEntity player,
            BlockPos consolePos, BlockPos speakerPos, String audioSource, String sourceUrl,
            long scheduledStartTime, long timelineStartTime,
            long syncEpoch, int syncGroupSize, int volume, float pitch, int range,
            SoundProfile profile, SpeakerChannelMode channelMode) {
        if (!isWithinDeliveryRadius(player, speakerPos) || !ServerPlayNetworking.canSend(player, PACKET_ID)) {
            return;
        }
        if ("local".equalsIgnoreCase(audioSource) && (player.getServerWorld().getServer().isDedicated()
                || !player.getServerWorld().getServer().isHost(player.getGameProfile()))) return;
        SpeakerPlayPacket packet = new SpeakerPlayPacket(
                consolePos, speakerPos, audioSource, sourceUrl, scheduledStartTime, timelineStartTime,
                System.currentTimeMillis(),
                0,
                syncEpoch,
                syncGroupSize,
                volume,
                pitch,
                range,
                (profile != null ? profile : SoundProfile.FULL).name(),
                channelMode != null ? channelMode.name() : SpeakerChannelMode.BOTH.name());
        var listener = ConcertAudioManager.listenerFor(player);
        ServerPlayNetworking.send(player, packet);
        listener.record(speakerPos, consolePos, syncEpoch);
        com.example.stagelink.StageDirectory.delivered(player,consolePos,speakerPos);
    }
}
