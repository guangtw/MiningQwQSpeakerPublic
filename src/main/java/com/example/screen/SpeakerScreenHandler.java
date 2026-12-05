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
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client.world != null) {
                var be = LoadedWorldAccess.getBlockEntity(client.world, speakerPos);
                if (be instanceof SpeakerBlockEntity s) {
                    speaker = s.resolveLineArrayRootEntityOrSelf();
                }
            }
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
    public boolean isAutoConnected() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        if (currentSpeaker == null || currentSpeaker.getWorld() == null) {
            return false;
        }

        if (!currentSpeaker.getWorld().isClient()) {
            return ConcertAudioManager.getConsolesAround(currentSpeaker.getWorld(), currentSpeaker.getPos(), 64) > 0;
        }

        if (currentSpeaker.getConsolePos() != null) {
            return true;
        }

        // 客户端回退：扫描附近已加载区块中的控制台方块实体
        int chunkRange = 4;
        int centerChunkX = currentSpeaker.getPos().getX() >> 4;
        int centerChunkZ = currentSpeaker.getPos().getZ() >> 4;
        long rangeSq = 64L * 64L;

        var world = currentSpeaker.getWorld();
        for (int chunkX = centerChunkX - chunkRange; chunkX <= centerChunkX + chunkRange; chunkX++) {
            for (int chunkZ = centerChunkZ - chunkRange; chunkZ <= centerChunkZ + chunkRange; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                var chunk = LoadedWorldAccess.getChunk(world, chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                for (var be : chunk.getBlockEntities().values()) {
                    if (be instanceof MusicConsoleBlockEntity
                            && currentSpeaker.getPos().getSquaredDistance(be.getPos()) <= rangeSq) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // 恢复默认配置
    public void resetToDefaults() {
        SpeakerBlockEntity currentSpeaker = getSpeaker();
        if (currentSpeaker != null) {
            currentSpeaker.resetToDefaults();
        }
    }
}
