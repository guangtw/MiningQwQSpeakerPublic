package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.SoundProfile;
import com.example.audio.SpeakerChannelMode;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.SpeakerBlockEntity;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 保存设置的网络包 - 支持控制台和音箱设置
 * 客户端 -> 服务器
 */
public record SaveSettingsPacket(BlockPos pos, SettingsType type, int volume, int range,
        int delay, SoundProfile profile, SpeakerChannelMode channelMode,
        boolean autoSave, boolean loopPlayback) implements CustomPayload {

    public enum SettingsType {
        CONSOLE, SPEAKER
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(SaveSettingsPacket.class);

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "save_settings");
    public static final CustomPayload.Id<SaveSettingsPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SaveSettingsPacket> CODEC = PacketCodec.of(
            SaveSettingsPacket::write,
            SaveSettingsPacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeEnumConstant(type);
        buf.writeInt(volume);
        buf.writeInt(range);
        buf.writeInt(delay);
        buf.writeEnumConstant(profile);
        buf.writeEnumConstant(channelMode);
        buf.writeBoolean(autoSave);
        buf.writeBoolean(loopPlayback);
    }

    public static SaveSettingsPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        SettingsType type = buf.readEnumConstant(SettingsType.class);
        int volume = buf.readInt();
        int range = buf.readInt();
        int delay = buf.readInt();
        SoundProfile profile = buf.readEnumConstant(SoundProfile.class);
        SpeakerChannelMode channelMode = buf.readEnumConstant(SpeakerChannelMode.class);
        boolean autoSave = buf.readBoolean();
        boolean loopPlayback = buf.readBoolean();
        return new SaveSettingsPacket(pos, type, volume, range, delay, profile, channelMode,
                autoSave, loopPlayback);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    /**
     * 注册网络包
     */
    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var world = context.player().getServerWorld();
                var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.pos());
                if (blockEntity == null) {
                    LOGGER.error("[SaveSettingsPacket] 错误: 指定位置没有BlockEntity: " + packet.pos());
                    return;
                }

                if (blockEntity instanceof SpeakerBlockEntity speaker && !speaker.canPlayerUse(context.player())) {
                    return;
                }
                if (blockEntity instanceof MusicConsoleBlockEntity console
                        && !ConsoleAccessControl.canControlConsole(context.player(), console)) {
                    return;
                }

                if (packet.type() == SettingsType.SPEAKER && blockEntity instanceof SpeakerBlockEntity speaker) {
                    SpeakerBlockEntity targetSpeaker = speaker.resolveLineArrayRootEntityOrSelf();
                    int oldVolume = targetSpeaker.getVolume();
                    int oldRange = targetSpeaker.getRange();
                    int oldDelay = targetSpeaker.getDelay();
                    SoundProfile oldProfile = targetSpeaker.getSoundProfile();
                    SpeakerChannelMode oldChannelMode = targetSpeaker.getChannelMode();
                    SoundProfile requestedProfile = packet.profile();
                    SoundProfile appliedProfile = targetSpeaker.getSpeakerType().sanitizeProfile(requestedProfile);
                    SpeakerChannelMode appliedChannelMode = packet.channelMode() != null
                            ? packet.channelMode()
                            : SpeakerChannelMode.BOTH;
                    boolean lineArrayType = targetSpeaker.isLineArrayType();

                    int volume = Math.clamp(packet.volume(), 0, 100);
                    int range = Math.clamp(packet.range(), 8, 64);
                    int delay = Math.clamp(packet.delay(), 0, 500);
                    boolean volumeChanged = oldVolume != volume;
                    boolean rangeChanged = oldRange != range;
                    boolean delayChanged = oldDelay != delay;
                    boolean profileChanged = oldProfile != appliedProfile;
                    boolean channelModeChanged = oldChannelMode != appliedChannelMode;

                    if (!volumeChanged && !rangeChanged && !delayChanged && !profileChanged && !channelModeChanged) {
                        return;
                    }

                    MusicConsoleBlockEntity linkedConsole = null;
                    var consolePos = targetSpeaker.getConsolePos();
                    if (consolePos != null
                            && LoadedWorldAccess.getBlockEntity(world, consolePos) instanceof MusicConsoleBlockEntity console) {
                        linkedConsole = console;
                    }

                    var synchronizedUnits = targetSpeaker.isLineArrayType()
                            ? targetSpeaker.getLineArrayUnits()
                            : java.util.List.of(targetSpeaker);

                    // 音箱设置：线阵时整列同步，保持“一个实体”的控制体验
                    for (SpeakerBlockEntity unit : synchronizedUnits) {
                        unit.setVolume(volume);
                        unit.setRange(range);
                        unit.setDelay(delay);
                        unit.setSoundProfile(appliedProfile);
                        unit.setChannelMode(appliedChannelMode);
                        unit.markDirty();
                    }

                    var state = world.getBlockState(targetSpeaker.getPos());
                    world.updateListeners(targetSpeaker.getPos(), state, state, 3);
                    if (world instanceof net.minecraft.server.world.ServerWorld syncWorld) {
                        for (SpeakerBlockEntity unit : synchronizedUnits) {
                            syncWorld.getChunkManager().markForUpdate(unit.getPos());
                        }
                    }

                    int effectiveVolume = linkedConsole != null
                            ? linkedConsole.getShapedVolumeForSpeaker(targetSpeaker)
                            : targetSpeaker.getVolume();
                    float shapedPitch = linkedConsole != null
                            ? linkedConsole.getSyncPitchForSpeaker(targetSpeaker)
                            : 1.0f;
                    int shapedRange = targetSpeaker.getEffectiveRange();

                    if (world instanceof net.minecraft.server.world.ServerWorld serverWorld) {
                        UpdateSpeakerSettingsPacket.sendToNearbyPlayers(
                                serverWorld,
                                targetSpeaker.getPos(),
                                targetSpeaker.getPos(),
                                effectiveVolume,
                                shapedPitch,
                                shapedRange,
                                targetSpeaker.getSoundProfile(),
                                targetSpeaker.getChannelMode());

                        if (delayChanged || profileChanged || channelModeChanged) {
                            if (linkedConsole != null
                                    && linkedConsole.isPlaying()
                                    && !linkedConsole.getCurrentAudioSource().isEmpty()
                                    && !linkedConsole.getSourceUrl().isEmpty()) {
                                long restartTime = System.currentTimeMillis() + 120L + targetSpeaker.getEffectiveDelayMs();
                                long timelineStart = linkedConsole.getPlaybackTimelineStartTime();
                                if (timelineStart <= 0L) {
                                    timelineStart = System.currentTimeMillis() - linkedConsole.getPlayProgress();
                                }

                                SpeakerPlayPacket.sendToNearbyPlayers(
                                        serverWorld,
                                        targetSpeaker.getPos(),
                                        linkedConsole.getPos(),
                                        targetSpeaker.getPos(),
                                        linkedConsole.getCurrentAudioSource(),
                                        linkedConsole.getSourceUrl(),
                                        restartTime,
                                        timelineStart,
                                        linkedConsole.getPlaybackSyncEpoch(),
                                        Math.max(1, linkedConsole.getTotalSpeakerCount()),
                                        effectiveVolume,
                                        shapedPitch,
                                        shapedRange,
                                        targetSpeaker.getSoundProfile(),
                                        targetSpeaker.getChannelMode());
                            }
                        }
                    }

                    LOGGER.info("[SaveSettingsPacket] 音箱设置已保存: volume=" + packet.volume()
                            + ", range=" + packet.range() + ", delay=" + packet.delay()
                            + ", profile=" + appliedProfile
                            + ", channelMode=" + appliedChannelMode
                            + (requestedProfile != appliedProfile ? " (requested=" + requestedProfile + ")" : ""));
                } else if (packet.type() == SettingsType.CONSOLE
                        && blockEntity instanceof MusicConsoleBlockEntity console) {
                    // 控制台设置
                    console.setAutoSaveEnabled(packet.autoSave());
                    console.setLoopPlaybackEnabled(packet.loopPlayback());
                    console.markDirty();
                    LOGGER.info("[SaveSettingsPacket] 控制台设置已保存: autoSave=" + packet.autoSave()
                            + ", loopPlayback=" + packet.loopPlayback());
                } else {
                    LOGGER.error("[SaveSettingsPacket] 错误: 类型不匹配 - 期望 " + packet.type()
                            + " 但找到 " + blockEntity.getClass().getName());
                }
            });
        });
    }

    /**
     * 客户端发送音箱设置到服务器
     */
    public static void send(BlockPos speakerPos, int volume, int range, int delay,
            SoundProfile profile, SpeakerChannelMode channelMode) {
        ClientPlayNetworking.send(new SaveSettingsPacket(speakerPos, SettingsType.SPEAKER,
                volume, range, delay, profile, channelMode,
                false, false));
    }

    /**
     * 客户端发送控制台设置到服务器
     */
    public static void sendConsole(BlockPos consolePos, boolean autoSave, boolean loopPlayback) {
        ClientPlayNetworking.send(new SaveSettingsPacket(consolePos, SettingsType.CONSOLE,
                0, 0, 0, SoundProfile.FULL, SpeakerChannelMode.BOTH,
                autoSave, loopPlayback));
    }
}
