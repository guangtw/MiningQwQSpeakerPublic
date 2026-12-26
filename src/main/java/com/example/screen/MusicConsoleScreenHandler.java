package com.example.screen;

import com.example.util.LoadedWorldAccess;
import com.example.block.MusicConsoleBlockEntity;
import com.example.network.SongListUpdatePacket;
import com.example.network.ConsoleQueueStatePacket;
import com.example.network.WorldLibrarySnapshotPacket;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

public class MusicConsoleScreenHandler extends ScreenHandler {
    private MusicConsoleBlockEntity blockEntity;
    private final World world;
    private final BlockPos consolePos;
    private final boolean remoteControl;
    private BlockPos accessDevice;
    public BlockPos accessDevice() { return accessDevice; }
    public void via(BlockPos device) { accessDevice=device; }

    private List<SongListUpdatePacket.SongEntry> importedSongs = new ArrayList<>();
    private List<String> playQueue = new ArrayList<>();
    private int currentQueueIndex = -1;
    private List<SongListUpdatePacket.PlaylistEntry> playlists = new ArrayList<>();
    private String currentPlaylistId = "";
    private String currentPlaylistName = "";
    private WorldLibrarySnapshotPacket worldLibrarySnapshot;
    private ConsoleQueueStatePacket queueState;

    // Client constructor with opening data
    public MusicConsoleScreenHandler(int syncId, PlayerInventory inventory, BlockPos consolePos) {
        this(syncId, inventory, null, consolePos, false);
    }

    // Client constructor for remote control mode
    public MusicConsoleScreenHandler(int syncId, PlayerInventory inventory, BlockPos consolePos,
            boolean remoteControl) {
        this(syncId, inventory, null, consolePos, remoteControl);
    }

    // Legacy client constructor fallback
    public MusicConsoleScreenHandler(int syncId, PlayerInventory inventory) {
        this(syncId, inventory, null, null, false);
    }

    // Server constructor
    public MusicConsoleScreenHandler(int syncId, PlayerInventory inventory, MusicConsoleBlockEntity blockEntity) {
        this(syncId, inventory, blockEntity, blockEntity != null ? blockEntity.getPos() : null, false);
    }

    // Server constructor for remote control mode
    public MusicConsoleScreenHandler(int syncId, PlayerInventory inventory,
            MusicConsoleBlockEntity blockEntity, boolean remoteControl) {
        this(syncId, inventory, blockEntity, blockEntity != null ? blockEntity.getPos() : null, remoteControl);
    }

    private MusicConsoleScreenHandler(int syncId, PlayerInventory inventory,
            MusicConsoleBlockEntity blockEntity, BlockPos consolePos, boolean remoteControl) {
        super(remoteControl ? ModScreens.REMOTE_CONSOLE_SCREEN_HANDLER : ModScreens.MUSIC_CONSOLE_SCREEN_HANDLER,
                syncId);
        this.world = inventory.player.getWorld();
        this.blockEntity = blockEntity;
        this.consolePos = consolePos;
        this.remoteControl = remoteControl;

        if (blockEntity != null) {
            syncDataFromBlockEntity();
        }

        // 控制台为自定义 GUI，不挂玩家背包槽，避免 E 键/物品栏与搜索输入冲突。
        // inventory 参数保留以兼容 ScreenHandler 构造约定。
    }

    private void syncDataFromBlockEntity() {
        MusicConsoleBlockEntity be = getBlockEntity();
        if (be == null) {
            return;
        }

        importedSongs.clear();
        for (String songId : be.getImportedSongs()) {
            var songInfo = be.getSongInfo(songId);
            if (songInfo != null) {
                importedSongs.add(new SongListUpdatePacket.SongEntry(
                        songInfo.id,
                        songInfo.name != null ? songInfo.name : "",
                        songInfo.artist != null ? songInfo.artist : "",
                        songInfo.album != null ? songInfo.album : "",
                        songInfo.playUrl != null ? songInfo.playUrl : "",
                        songInfo.duration));
            }
        }

        playQueue.clear();
        playQueue.addAll(be.getPlayQueue());
        currentQueueIndex = be.getCurrentQueueIndex();

        playlists.clear();
        for (MusicConsoleBlockEntity.Playlist playlist : be.getPlaylistsSnapshot()) {
            if (playlist == null) {
                continue;
            }
            playlists.add(new SongListUpdatePacket.PlaylistEntry(
                    playlist.playlistId(),
                    playlist.name() != null ? playlist.name() : "",
                    playlist.source() != null ? playlist.source() : "local",
                    playlist.trackSongIds() != null
                            ? new ArrayList<>(playlist.trackSongIds())
                            : new ArrayList<>()));
        }
        currentPlaylistId = be.getCurrentPlaylistId();
        currentPlaylistName = be.getCurrentPlaylistName();
    }

    public void updateSongList(SongListUpdatePacket packet) {
        this.importedSongs = packet.importedSongs();
        this.playQueue = packet.playQueue();
        this.currentQueueIndex = packet.currentQueueIndex();
        this.playlists = packet.playlists();
        this.currentPlaylistId = packet.currentPlaylistId();
        this.currentPlaylistName = packet.currentPlaylistName();
    }

    public void updateWorldLibrary(WorldLibrarySnapshotPacket packet) {
        if (packet != null && packet.consolePos().equals(consolePos)) {
            worldLibrarySnapshot = packet;
        }
    }

    private com.example.network.StageRigPacket rig;
    public void updateRig(com.example.network.StageRigPacket snapshot) { rig = snapshot; }
    public com.example.network.StageRigPacket rig() { return rig; }

    public void updateQueueState(ConsoleQueueStatePacket packet) {
        if (packet != null && packet.consolePos().equals(consolePos)) {
            queueState = packet;
        }
    }

    public WorldLibrarySnapshotPacket getWorldLibrarySnapshot() {
        return worldLibrarySnapshot;
    }

    public ConsoleQueueStatePacket getQueueState() {
        return queueState;
    }

    public List<SongListUpdatePacket.SongEntry> getImportedSongs() {
        return importedSongs;
    }

    public List<String> getPlayQueue() {
        return playQueue;
    }

    public int getCurrentQueueIndex() {
        return currentQueueIndex;
    }

    public List<SongListUpdatePacket.PlaylistEntry> getPlaylists() {
        return playlists;
    }

    public String getCurrentPlaylistId() {
        return currentPlaylistId;
    }

    public String getCurrentPlaylistName() {
        return currentPlaylistName;
    }

    public BlockPos getConsolePos() {
        return consolePos;
    }

    @Override
    public boolean canUse(net.minecraft.entity.player.PlayerEntity player) {
        if (player == null || player.getWorld() != world) return false;
        if (remoteControl) {
            var target = getBlockEntity();
            return target != null && !target.isRemoved() && target.getWorld() == world
                    && com.example.network.ConsoleAccessControl.canControlConsole(player,target);
        }

        MusicConsoleBlockEntity be = getBlockEntity();
        if (be != null) {
            return be.canPlayerUse(player);
        }
        if (consolePos == null || !world.isClient()) {
            return false;
        }
        return player.squaredDistanceTo(
                consolePos.getX() + 0.5,
                consolePos.getY() + 0.5,
                consolePos.getZ() + 0.5) <= 128.0 * 128.0;
    }

    @Override
    public ItemStack quickMove(net.minecraft.entity.player.PlayerEntity player, int index) {
        return ItemStack.EMPTY;
    }

    public MusicConsoleBlockEntity getBlockEntity() {
        if (blockEntity == null && consolePos != null) {
            blockEntity = LoadedWorldAccess.getBlockEntity(world, consolePos, MusicConsoleBlockEntity.class);
        }
        return blockEntity;
    }

    public boolean isRemoteControl() {
        return remoteControl;
    }
}
