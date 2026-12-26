package com.example.screen;

import com.example.util.LoadedWorldAccess;
import com.example.audio.ConcertAudioManager;
import com.example.audio.SpeakerChannelMode;
import com.example.audio.SpeakerType;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.SpeakerBlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.util.math.BlockPos;

/**
 * 统一音箱ScreenHandler - 音乐会音频系统（支持三种音色角色）
 *
 * 所有音箱类型共享同一个ScreenHandler，但通过SpeakerType区分音色角色。
 */
public class SpeakerScreenHandler extends ScreenHandler {

    private SpeakerBlockEntity speaker;
    private final BlockPos speakerPos;
    private final net.minecraft.world.World world;

    // 客户端构造器（用于创建菜单时）
    public SpeakerScreenHandler(int syncId, PlayerInventory inventory, BlockPos speakerPos) {
        this(syncId, inventory, null, speakerPos);
    }

    // 旧客户端构造器兜底
    public SpeakerScreenHandler(int syncId, PlayerInventory inventory) {
        this(syncId, inventory, null, null);
    }

    // 服务器端构造器
    public SpeakerScreenHandler(int syncId, PlayerInventory inventory, SpeakerBlockEntity speaker) {
        this(syncId, inventory, speaker, speaker != null ? speaker.getPos() : null);
    }

    private SpeakerScreenHandler(int syncId, PlayerInventory inventory, SpeakerBlockEntity speaker,
            BlockPos speakerPos) {
        super(ModScreens.SPEAKER_SCREEN_HANDLER, syncId);
        this.speaker = speaker;
        this.speakerPos = speakerPos;
        this.world = inventory.player.getWorld();
    }

    @Override
    public boolean canUse(PlayerEntity player) {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        if (currentSpeaker != null) {
            return currentSpeaker.canPlayerUse(player);
        }
        if (speakerPos == null) {
            return false;
        }
        return player.squaredDistanceTo(
                speakerPos.getX() + 0.5,
                speakerPos.getY() + 0.5,
                speakerPos.getZ() + 0.5) <= 64;
    }

    @Override
    public ItemStack quickMove(PlayerEntity player, int slot) {
        // 音箱没有物品槽，直接返回空
        return ItemStack.EMPTY;
    }

    public SpeakerBlockEntity getSpeaker() {
        if (speaker == null && speakerPos != null) {
            var be = LoadedWorldAccess.getBlockEntity(world, speakerPos);
            if (be instanceof SpeakerBlockEntity s) speaker = s.resolveLineArrayRootEntityOrSelf();
        }
        return speaker;
    }

    public boolean hasSpeaker() {
        return getSpeaker() != null;
    }

    // 获取音响类型（三种音色角色）
    public SpeakerType getSpeakerType() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getSpeakerType() : SpeakerType.TWEETER;
    }

    // 获取当前音量
    public int getVolume() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getVolume() : 100;
    }

    // 获取当前范围
    public int getRange() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getRange() : 32;
    }

    // 获取当前延迟
    public int getDelay() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getDelay() : 0;
    }

    // 获取当前音效配置
    public com.example.audio.SoundProfile getSoundProfile() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getSoundProfile() : com.example.audio.SoundProfile.FULL;
    }

    public SpeakerChannelMode getChannelMode() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        return currentSpeaker != null ? currentSpeaker.getChannelMode() : SpeakerChannelMode.BOTH;
    }

    // 检查是否自动连接到任意控制台（范围内）
    public boolean isAutoConnected() { return owner()!=null; }

    public BlockPos owner() {
        var device=getSpeaker();
        if (device==null || device.getWorld()==null) return null;
        if (device.getWorld().isClient()) return device.getConsolePos();
        return com.example.audio.SpeakerConsoleBinder.pickNearestSpeaker(device.getPos(),
                ConcertAudioManager.getLoadedConsoles(device.getWorld()).stream()
                        .filter(c->!c.isRemoved()).map(c->new com.example.audio.SpeakerConsoleBinder.Candidate(
                                c.getPos(),c.binderPlacementOrder())).toList());
    }

    // 恢复默认配置
    public void resetToDefaults() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        if (currentSpeaker != null) {
            currentSpeaker.resetToDefaults();
        }
    }
}
