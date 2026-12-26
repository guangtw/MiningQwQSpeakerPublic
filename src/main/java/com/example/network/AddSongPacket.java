package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.NeteaseMusicAPI;
import com.example.block.MusicConsoleBlockEntity;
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
 * 添加歌曲到音乐控制台的网络包
 * 客户端 -> 服务器
 */
public record AddSongPacket(BlockPos consolePos, String songId, String songName,
        String artist, String album, String playUrl, long duration, String albumPic,
        boolean playNow) implements CustomPayload {

    private static final Logger LOGGER = LoggerFactory.getLogger(AddSongPacket.class);

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "add_song");
    public static final CustomPayload.Id<AddSongPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, AddSongPacket> CODEC = PacketCodec.of(
            AddSongPacket::write,
            AddSongPacket::read);

    public AddSongPacket {
        String submitted = songId == null || songId.length() > 256 ? "" : songId;
        var safe = new com.example.data.WorldSong(submitted, songName, artist, album, playUrl, duration, albumPic);
        songId = safe.id();
        songName = safe.name();
        artist = safe.artist();
        album = safe.album();
        playUrl = safe.playUrl();
        albumPic = safe.albumPic();
        duration = safe.duration();
    }

    public AddSongPacket(BlockPos consolePos, NeteaseMusicAPI.SongInfo song) {
        this(consolePos, song, false);
    }

    public AddSongPacket(BlockPos consolePos, NeteaseMusicAPI.SongInfo song, boolean playNow) {
        this(consolePos,
                song.id != null ? song.id : "",
                song.name != null ? song.name : "",
                song.artist != null ? song.artist : "",
                song.album != null ? song.album : "",
                song.playUrl != null ? song.playUrl : "",
                song.duration,
                song.albumPic != null ? song.albumPic : "",
                playNow);
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeString(songId);
        buf.writeString(songName);
        buf.writeString(artist);
        buf.writeString(album);
        buf.writeString(playUrl);
        buf.writeLong(duration);
        buf.writeString(albumPic != null ? albumPic : "");
        buf.writeBoolean(playNow);
    }

    public static AddSongPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        String songId = buf.readString();
        String songName = buf.readString();
        String artist = buf.readString();
        String album = buf.readString();
        String playUrl = buf.readString();
        long duration = buf.readLong();
        String albumPic = buf.readString();
        boolean playNow = buf.isReadable() && buf.readBoolean();
        return new AddSongPacket(pos, songId, songName, artist, album, playUrl, duration, albumPic, playNow);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                LOGGER.info("[AddSongPacket] 服务器收到歌曲添加请求，位置: " + packet.consolePos());
                if (packet.songId().isEmpty()) return;
                var world = context.player().getServerWorld();
                var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (blockEntity instanceof MusicConsoleBlockEntity console) {
                    if (!ConsoleAccessControl.canControlConsole(context.player(), console)) {
                        LOGGER.error("[AddSongPacket] 玩家距离过远，拒绝添加歌曲: "
                                + context.player().getName().getString());
                        return;
                    }

                    if (!com.example.stagelink.Asset.acceptable(packet.songId(),packet.playUrl(),packet.duration())) return;
                    NeteaseMusicAPI.SongInfo song = new NeteaseMusicAPI.SongInfo();
                    song.id = packet.songId();
                    song.name = packet.songName();
                    song.artist = packet.artist();
                    song.album = packet.album();
                    song.playUrl = packet.playUrl();
                    song.duration = packet.duration();
                    song.albumPic = packet.albumPic();
                    if (packet.playNow()) {
                        LOGGER.info("[AddSongPacket] 搜索直达播放: " + song.name);
                        console.playSongNow(song);
                    } else {
                        LOGGER.info("[AddSongPacket] 添加歌曲到控制台: " + song.name);
                        console.addImportedSong(song);
                        if (com.example.stagelink.Asset.valid(song.playUrl)) {
                            com.example.stagelink.StageDirectory.imported(context.player(),song.playUrl);
                            WorldLibraryCommandPacket.broadcastSnapshot(console,com.example.data.WorldMusicLibraryService.get(world));
                        }
                    }
                } else {
                    LOGGER.error("[AddSongPacket] 错误: 指定位置没有找到MusicConsoleBlockEntity，实际类型: "
                            + (blockEntity != null ? blockEntity.getClass().getName() : "null"));
                }
            });
        });
    }

    public static void send(BlockPos consolePos, NeteaseMusicAPI.SongInfo song) {
        send(consolePos, song, false);
    }

    public static void send(BlockPos consolePos, NeteaseMusicAPI.SongInfo song, boolean playNow) {
        if (song == null) {
            LOGGER.error("[AddSongPacket] 无法发送空歌曲");
            return;
        }
        if (consolePos == null) {
            LOGGER.error("[AddSongPacket] 无法发送歌曲: BlockPos为null");
            return;
        }
        LOGGER.info("[AddSongPacket] 准备发送歌曲: " + song.name + " (ID: " + song.id + ")"
                + (playNow ? " [playNow]" : ""));
        ClientPlayNetworking.send(new AddSongPacket(consolePos, song, playNow));
    }

    public static void send(NeteaseMusicAPI.SongInfo song) {
        if (song == null) {
            LOGGER.error("[AddSongPacket] 无法发送空歌曲");
            return;
        }
        ClientHandler.sendCurrent(song);
    }

    private static final class ClientHandler {
        static void sendCurrent(NeteaseMusicAPI.SongInfo song) {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client.currentScreen instanceof com.example.screen.MusicConsoleScreen screen) {
                BlockPos pos = screen.getScreenHandler().getConsolePos();
                send(pos, song);
            } else {
                LOGGER.error("[AddSongPacket] 无法发送歌曲: 当前界面不是MusicConsoleScreen");
            }
        }
    }
}
