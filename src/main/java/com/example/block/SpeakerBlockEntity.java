package com.example.block;

import com.example.util.LoadedWorldAccess;
import com.example.audio.ConcertAudioManager;
import com.example.audio.SoundProfile;
import com.example.audio.SpeakerChannelMode;
import com.example.audio.SpeakerType;
import com.example.network.StopSpeakerPacket;
import com.example.screen.SpeakerScreenHandler;
import com.example.util.SaveSafety;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.BlockEntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.listener.ClientPlayPacketListener;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockEntityUpdateS2CPacket;
import net.minecraft.screen.NamedScreenHandlerFactory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.server.world.ServerWorld;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一音箱BlockEntity - 音乐会音频系统（支持三种音色角色 + Delay调度）
 *
 * 职责：
 * 1. 保存音箱的基本状态（音量、范围、延迟、音效配置）
 * 2. 保存与控制台的关系（直接使用BlockPos）
 * 3. 通过SoundProfile实现不同的听觉效果
 * 4. 支持三种音响类型（Tweeter/Subwoofer/Surround）作为音色角色
 * 5. 支持Delay调度播放（核心声场功能）
 *
 * 三种音响类型只是"音色角色"，不是物理分频器。
 * 每种类型有默认配置，但玩家可以完全自定义。
 */
public class SpeakerBlockEntity extends BlockEntity
        implements NamedScreenHandlerFactory, ExtendedScreenHandlerFactory<BlockPos> {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpeakerBlockEntity.class);

    // 音响类型（三种音色角色）
    private SpeakerType speakerType = SpeakerType.TWEETER; // 默认为高音

    // 基础音频参数
    private int volume = 80; // 音量 0-100（默认 80%，留足上下限）
    private int range = 32; // 声音范围（格）
    private int delay = 0; // 额外延迟（毫秒）
    private SoundProfile soundProfile = SoundProfile.FULL; // 音效配置
    private SpeakerChannelMode channelMode = SpeakerChannelMode.BOTH; // 声道模式

    // 播放状态
    private boolean isPlaying = false;
    private int playProgress = 0;
    private int totalDuration = 0;

    // 配对信息
    private BlockPos consolePos = null; // 配对控制台位置

    // 设备标识
    private String customName = "";

    // 标记是否是首次创建（用于应用默认值）
    private boolean isFirstCreation = true;

    // ==================== Delay调度播放相关 ====================
    // 调度播放相关字段
    private boolean isScheduled = false; // 是否已调度
    private long scheduledStartTime = 0; // 调度开始时间
    private long playbackStartTime = 0; // 实际播放开始时间

    public SpeakerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void setWorld(World world) {
        super.setWorld(world);
        if (world != null && !world.isClient()) {
            ConcertAudioManager.registerSpeaker(this);
        }
    }

    @Override
    public void cancelRemoval() {
        super.cancelRemoval();
        if (world != null && !world.isClient()) {
            ConcertAudioManager.registerSpeaker(this);
        }
    }

    /**
     * 注意：{@link #markRemoved()} 在「拆方块」和「区块卸载/退档」时都会调用。
     * 退档时绝不能 stopPlayback / 发包 / markDirty，否则会在存盘过程中改写大量方块实体 → 半截档/空世界。
     * 真正拆除时的清理走 {@link #onBlockBroken()}。
     */
    @Override
    public void markRemoved() {
        if (world != null && !world.isClient()) {
            ConcertAudioManager.unregisterSpeaker(this);
        }
        super.markRemoved();
    }

    /** 方块被玩家/爆炸真正拆除时调用（非退档卸载）。 */
    public void onBlockBroken() {
        if (world == null || world.isClient()) {
            return;
        }
        // 只清运行时状态，不再 markDirty（实体即将删除）
        isPlaying = false;
        isScheduled = false;
        playProgress = 0;
        if (world instanceof ServerWorld serverWorld) {
            try {
                StopSpeakerPacket.sendToNearbyPlayers(serverWorld, pos, pos);
            } catch (Throwable ignored) {
            }
        }
        ConcertAudioManager.unregisterSpeaker(this);
    }

    /**
     * 各音箱方块 {@code onStateReplaced} 共用：仅在真拆除时清理（须在 super 之前调用）。
     */
    public static void handleStateReplaced(World world, BlockPos pos, BlockState state, BlockState newState) {
        if (world == null || world.isClient() || state.isOf(newState.getBlock())) {
            return;
        }
        if (LoadedWorldAccess.getBlockEntity(world, pos) instanceof SpeakerBlockEntity speaker) {
            speaker.onBlockBroken();
        }
    }

    /**
     * 创建时设置音响类型并应用默认参数
     * 由方块在创建BlockEntity时调用
     */
    public void initializeSpeakerType(SpeakerType type) {
        this.speakerType = type;
        applyTypeDefaults();
        this.isFirstCreation = false;
        markDirty();
    }

    /**
     * 应用当前类型的默认参数
     */
    public void applyTypeDefaults() {
        if (speakerType == null) {
            speakerType = SpeakerType.TWEETER;
        }
        this.volume = speakerType.getDefaultVolume();
        this.range = speakerType.getDefaultRange();
        this.delay = speakerType.getDefaultDelay();
        this.soundProfile = speakerType.getDefaultProfile();
        this.channelMode = SpeakerChannelMode.BOTH;
    }

    /**
     * 恢复为当前类型的默认配置
     */
    public void resetToDefaults() {
        applyTypeDefaults();
        markDirty();
    }

    /**
     * 服务器tick更新
     * 核心功能：检查调度播放时间是否到达
     */
    public void serverTick() {
        // 存盘/关服窗口：禁止推进调度/完成逻辑（避免与 Saving worlds 竞态）
        if (world != null && !SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }
        // 检查是否有调度的播放任务
        if (isScheduled && !isPlaying) {
            long currentTime = System.currentTimeMillis();
            if (currentTime >= scheduledStartTime) {
                // 时间到了，开始播放
                startScheduledPlayback();
            }
        }

        // 更新播放进度
        if (isPlaying && totalDuration > 0) {
            playProgress = (int) (System.currentTimeMillis() - playbackStartTime);

            // 检查播放完成
            if (playProgress >= totalDuration) {
                onPlaybackComplete();
            }
        }
    }

    /**
     * 调度播放（服务器端调用）
     * 由 MusicConsoleBlockEntity 在播放时调用
     * <p>
     * 运行时态不 markDirty：writeNbt 本就不落盘 IsPlaying/IsScheduled；
     * 脏写会在 ESC autosave 时把大量音箱 chunk 推进写队列 → 放大半截档面。
     *
     * @param audioSource 音频源标识
     * @param sourceUrl   音频URL
     * @param startTime   服务器调度好的播放时间戳
     */
    public void schedulePlayback(String audioSource, String sourceUrl, long startTime, int duration) {
        this.scheduledStartTime = startTime;
        this.totalDuration = duration;
        this.isScheduled = true;
        this.isPlaying = false;

        LOGGER.info("[SpeakerBlockEntity] 音箱 " + pos + " 已调度播放，开始时间=" + startTime +
                "，当前时间=" + System.currentTimeMillis() +
                "，delay=" + (startTime - System.currentTimeMillis()) + "ms");
    }

    /**
     * 开始调度的播放
     */
    private void startScheduledPlayback() {
        this.isPlaying = true;
        this.isScheduled = false;
        this.playbackStartTime = scheduledStartTime;
        this.playProgress = 0;

        LOGGER.info("[SpeakerBlockEntity] 音箱 " + pos + " 开始播放，调度延迟=" +
                (System.currentTimeMillis() - scheduledStartTime) + "ms");
    }

    /**
     * 播放完成处理（运行时态，不 markDirty）
     */
    private void onPlaybackComplete() {
        isPlaying = false;
        playProgress = 0;
        LOGGER.info("[SpeakerBlockEntity] 音箱 " + pos + " 播放完成");
    }

    /**
     * 停止播放（运行时态，不 markDirty；持久字段见 writeNbt 清零策略）
     */
    public void stopPlayback() {
        isPlaying = false;
        isScheduled = false;
        playProgress = 0;
        LOGGER.info("[SpeakerBlockEntity] 音箱 " + pos + " 停止播放");
    }

    /**
     * 从服务器同步播放状态（运行时字段）。
     * <b>禁止</b> markDirty：播放进度每秒同步，写盘会在 autosave 时把大量音箱 chunk 打成半截档。
     */
    public void syncPlayStateFromServer(boolean playing, int progress, int duration, long serverTimestamp) {
        this.isPlaying = playing;
        this.isScheduled = false;
        this.playProgress = progress;
        this.totalDuration = duration;
        this.playbackStartTime = playing
                ? Math.max(0L, serverTimestamp - Math.max(0, progress))
                : 0L;
    }

    /** 存盘窗口禁止脏写 — docs/save-corruption-lessons.md §3.2 */
    @Override
    public void markDirty() {
        if (!SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }
        super.markDirty();
    }

    @Override
    public Text getDisplayName() {
        if (!customName.isEmpty()) {
            return Text.literal(customName);
        }
        String typeName = speakerType != null ? speakerType.getDisplayName() : "音箱";
        if (isLineArrayType()) {
            int units = getLineArrayUnitCount();
            return Text.literal(typeName + " x" + units + " [" + getShortId() + "]");
        }
        return Text.literal(typeName + " [" + getShortId() + "]");
    }

    @Override
    public ScreenHandler createMenu(int syncId, PlayerInventory inventory, PlayerEntity player) {
        return new SpeakerScreenHandler(syncId, inventory, this);
    }

    @Override
    public BlockPos getScreenOpeningData(net.minecraft.server.network.ServerPlayerEntity player) {
        return this.pos;
    }

    // ==================== ID生成 ====================

    /**
     * 获取4位短ID（从位置生成，用于显示）
     */
    public String getShortId() {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        int hash = pos.hashCode();
        StringBuilder sb = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            sb.append(chars.charAt((int) (Math.abs((long) (hash >> (i * 8))) % chars.length())));
        }
        return sb.toString();
    }

    // ==================== 配对管理 ====================

    public BlockPos getConsolePos() {
        return consolePos;
    }

    public void setConsolePos(BlockPos pos) {
        this.consolePos = pos;
        markDirty();
    }

    // ==================== Getters and Setters ====================

    public SpeakerType getSpeakerType() {
        return speakerType;
    }

    public void setSpeakerType(SpeakerType type) {
        this.speakerType = type != null ? type : SpeakerType.TWEETER;
        markDirty();
    }

    public int getVolume() {
        return volume;
    }

    public void setVolume(int volume) {
        this.volume = Math.max(0, Math.min(100, volume));
        markDirty();
    }

    public int getRange() {
        return range;
    }

    public void setRange(int range) {
        this.range = Math.max(8, Math.min(64, range));
        markDirty();
    }

    public int getDelay() {
        return delay;
    }

    public void setDelay(int delay) {
        this.delay = Math.max(0, Math.min(500, delay));
        markDirty();
    }

    public SoundProfile getSoundProfile() {
        return soundProfile;
    }

    public void setSoundProfile(SoundProfile profile) {
        SpeakerType type = speakerType != null ? speakerType : SpeakerType.TWEETER;
        this.soundProfile = type.sanitizeProfile(profile);
        markDirty();
    }

    public SpeakerChannelMode getChannelMode() {
        return channelMode != null ? channelMode : SpeakerChannelMode.BOTH;
    }

    public void setChannelMode(SpeakerChannelMode mode) {
        this.channelMode = mode != null ? mode : SpeakerChannelMode.BOTH;
        markDirty();
    }

    public int getEffectiveRange() {
        int base = Math.max(8, Math.min(64, range));
        return switch (speakerType) {
            case TWEETER -> Math.min(base, 28);
            // 低音需要更宽的场地填充感，不宜压得过近导致“只在贴脸有量、远处没氛围”。
            case SUBWOOFER -> Math.min(base, 32);
            case SURROUND -> Math.max(base, 40);
            case LINE_ARRAY -> Math.max(base, 48);
        };
    }

    public boolean isLineArrayType() {
        return speakerType == SpeakerType.LINE_ARRAY;
    }

    public BlockPos getLineArrayRootPos() {
        if (world == null || !isLineArrayType()) {
            return pos;
        }
        int y = pos.getY();
        int x = pos.getX();
        int z = pos.getZ();
        while (y > world.getBottomY()) {
            BlockPos below = new BlockPos(x, y - 1, z);
            if (!isLineArrayColumnNeighbor(below)) {
                break;
            }
            y--;
        }
        return new BlockPos(x, y, z);
    }

    public int getLineArrayUnitCount() {
        if (world == null || !isLineArrayType()) {
            return 1;
        }
        BlockPos root = getLineArrayRootPos();
        int count = 0;
        for (int y = root.getY(); y <= world.getTopYInclusive(); y++) {
            BlockPos current = new BlockPos(root.getX(), y, root.getZ());
            if (!isLineArrayColumnNeighbor(current)) {
                break;
            }
            count++;
        }
        return Math.max(1, count);
    }

    /**
     * Same column line-array unit: vertical neighbor, same type, same facing.
     * One block = one array module; stacked modules auto-compose a hang array.
     */
    private boolean isLineArrayColumnNeighbor(BlockPos neighborPos) {
        if (!(LoadedWorldAccess.getBlockEntity(world, neighborPos) instanceof SpeakerBlockEntity neighbor)
                || !neighbor.isLineArrayType()) {
            return false;
        }
        var selfState = getCachedState();
        var neighborState = neighbor.getCachedState();
        if (selfState.contains(LineArraySpeakerBlock.FACING)
                && neighborState.contains(LineArraySpeakerBlock.FACING)) {
            return selfState.get(LineArraySpeakerBlock.FACING)
                    == neighborState.get(LineArraySpeakerBlock.FACING);
        }
        return true;
    }

    public boolean isLineArrayRoot() {
        return !isLineArrayType() || pos.equals(getLineArrayRootPos());
    }

    public SpeakerBlockEntity resolveLineArrayRootEntityOrSelf() {
        if (world == null || !isLineArrayType()) {
            return this;
        }
        BlockPos rootPos = getLineArrayRootPos();
        if (LoadedWorldAccess.getBlockEntity(world, rootPos) instanceof SpeakerBlockEntity root) {
            return root;
        }
        return this;
    }

    public List<SpeakerBlockEntity> getLineArrayUnits() {
        List<SpeakerBlockEntity> units = new ArrayList<>();
        if (world == null || !isLineArrayType()) {
            units.add(this);
            return units;
        }
        BlockPos root = getLineArrayRootPos();
        for (int y = root.getY(); y <= world.getTopYInclusive(); y++) {
            BlockPos current = new BlockPos(root.getX(), y, root.getZ());
            if (!isLineArrayColumnNeighbor(current)) {
                break;
            }
            if (LoadedWorldAccess.getBlockEntity(world, current) instanceof SpeakerBlockEntity speaker) {
                units.add(speaker);
            }
        }
        if (units.isEmpty()) {
            units.add(this);
        }
        return units;
    }

    public int getEffectiveDelayMs() {
        int profileDelay = (int) soundProfile.getExtraDelayMs();
        return Math.max(0, Math.min(1000, delay + profileDelay));
    }

    public float getComputedVolumeScale() {
        float profileVolume = soundProfile.getVolumeModifier();

        if (soundProfile == SoundProfile.FULL) {
            return switch (speakerType) {
                case TWEETER -> 1.00f;
                case SUBWOOFER -> 1.12f;
                case SURROUND -> 0.95f;
                case LINE_ARRAY -> 1.08f;
            };
        }

        return switch (speakerType) {
            case TWEETER -> profileVolume * 0.95f;
            case SUBWOOFER -> profileVolume * 1.30f;
            case SURROUND -> profileVolume * 0.75f;
            case LINE_ARRAY -> profileVolume * 1.08f;
        };
    }

    public boolean isPlaying() {
        return isPlaying;
    }

    public void setPlaying(boolean playing) {
        // 运行时态：不 markDirty（与 schedulePlayback / syncPlayStateFromServer 一致）
        isPlaying = playing;
    }

    public int getPlayProgress() {
        return playProgress;
    }

    public void setPlayProgress(int progress) {
        // 运行时态：不 markDirty
        this.playProgress = progress;
    }

    public int getTotalDuration() {
        return totalDuration;
    }

    public void setTotalDuration(int duration) {
        // 时长可随曲目变化；不因播放进度刷脏 chunk
        this.totalDuration = duration;
    }

    // ==================== Delay调度相关 Getters ====================

    public boolean isScheduled() {
        return isScheduled;
    }

    public boolean canPlayerUse(PlayerEntity player) {
        return player != null && player.getAbilities().allowModifyWorld && !isRemoved() && world == player.getWorld()
                && player.squaredDistanceTo(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 64;
    }

    // ==================== NBT 数据持久化 ====================

    @Override
    protected void writeNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.writeNbt(nbt, registryLookup);

        // 保存音响类型
        nbt.putString("SpeakerType", speakerType != null ? speakerType.name() : SpeakerType.TWEETER.name());

        nbt.putInt("Volume", volume);
        nbt.putInt("Range", range);
        nbt.putInt("Delay", delay);
        nbt.putString("SoundProfile", soundProfile.name());
        nbt.putString("ChannelMode", getChannelMode().name());
        // 运行时播放/调度态禁止落盘（设置/配对/音量仍保存）
        nbt.putBoolean("IsPlaying", false);
        nbt.putInt("PlayProgress", 0);
        nbt.putInt("TotalDuration", totalDuration);
        nbt.putString("CustomName", customName);
        nbt.putLong("LastServerTimestamp", 0L);
        nbt.putBoolean("IsFirstCreation", isFirstCreation);

        nbt.putBoolean("IsScheduled", false);
        nbt.putLong("ScheduledStartTime", 0L);
        nbt.putString("ScheduledAudioSource", "");
        nbt.putString("ScheduledSourceUrl", "");
        nbt.putLong("PlaybackStartTime", 0L);

        nbt.putBoolean("HasConsolePos", consolePos != null);
        if (consolePos != null) {
            nbt.putLong("ConsolePos", consolePos.asLong());
        } else {
            nbt.putLong("ConsolePos", 0);
        }
    }

    @Override
    public void readNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.readNbt(nbt, registryLookup);

        // 读取音响类型（兼容旧数据：如果没有则默认为TWEETER）
        String typeName = nbt.getString("SpeakerType");
        speakerType = SpeakerType.fromString(typeName);

        volume = nbt.getInt("Volume");
        range = nbt.getInt("Range");
        delay = nbt.getInt("Delay");

        String profileName = nbt.getString("SoundProfile");
        try {
            soundProfile = SoundProfile.valueOf(profileName);
        } catch (IllegalArgumentException e) {
            soundProfile = SoundProfile.FULL;
        }
        soundProfile = speakerType.sanitizeProfile(soundProfile);

        channelMode = SpeakerChannelMode.fromString(nbt.getString("ChannelMode"));

        isPlaying = nbt.getBoolean("IsPlaying");
        playProgress = nbt.getInt("PlayProgress");
        totalDuration = nbt.getInt("TotalDuration");
        customName = nbt.getString("CustomName");
        isFirstCreation = nbt.getBoolean("IsFirstCreation");

        // 读取调度播放状态
        isScheduled = nbt.getBoolean("IsScheduled");
        scheduledStartTime = nbt.getLong("ScheduledStartTime");
        playbackStartTime = nbt.getLong("PlaybackStartTime");

        long posLong = nbt.getLong("ConsolePos");
        if (posLong != 0 || nbt.getBoolean("HasConsolePos")) {
            consolePos = BlockPos.fromLong(posLong);
        } else {
            consolePos = null;
        }

        // 仅在服务端读档阶段清理旧会话状态；客户端网络同步不能在这里被清空。
        boolean shouldSanitizeStartupState = (world == null || !world.isClient());
        if (shouldSanitizeStartupState && (isPlaying || isScheduled)) {
            isPlaying = false;
            isScheduled = false;
            playProgress = 0;
            scheduledStartTime = 0L;
            playbackStartTime = 0L;
        }
    }

    // ==================== 网络同步 ====================

    @Nullable
    @Override
    public Packet<ClientPlayPacketListener> toUpdatePacket() {
        return BlockEntityUpdateS2CPacket.create(this);
    }

    @Override
    public NbtCompound toInitialChunkDataNbt(net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        return createNbt(registryLookup);
    }
}
