package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.AudioOutputMode;
import com.example.block.MusicConsoleBlockEntity;
import com.example.screen.ScreenDisplayMode;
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
 * 控制台控制指令（C2S）
 *
 * 目标：确保播放控制在服务端执行，避免客户端本地状态与服务器脱节。
 */
public record ConsoleControlPacket(BlockPos consolePos, Action action, String songId, String extra)
        implements CustomPayload {

    public enum Action {
        TOGGLE_PLAY_PAUSE,
        NEXT,
        PREVIOUS,
        STOP,
        PLAY_SONG,
        ADD_TO_QUEUE,
        REMOVE_FROM_QUEUE,
        CLEAR_QUEUE,
        REMOVE_SONG,
        RENAME_SONG,
        SEEK,
        SET_STAGE_SCREEN_URL,
        SET_STAGE_AUDIO_URL,
        SET_AUDIO_OUTPUT_MODE,
        SYNC_STAGE_SCREENS,
        SET_SCREEN_DISPLAY_MODE,
        SET_CURRENT_PLAYLIST,
        REMOVE_PLAYLIST,
        /** 开启巨幕歌词模式并广播同步（联机） */
        SHOW_STAGE_LYRICS, REQUEST_RIG, RENAME_CONSOLE, PUSH_STAGE, STANDBY
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ConsoleControlPacket.class);

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "console_control");
    public static final CustomPayload.Id<ConsoleControlPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, ConsoleControlPacket> CODEC = PacketCodec.of(
            ConsoleControlPacket::write,
            ConsoleControlPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        if (!publishable(action,songId,extra)) throw new IllegalArgumentException("Invalid shared media link");
        buf.writeBlockPos(consolePos);
        buf.writeEnumConstant(action);
        buf.writeString(songId != null ? songId : "");
        buf.writeString(extra != null ? extra : "");
    }

    public static ConsoleControlPacket read(PacketByteBuf buf) {
        BlockPos pos=buf.readBlockPos();
        Action action=buf.readEnumConstant(Action.class);
        return new ConsoleControlPacket(pos, action,
                buf.readString(action==Action.PUSH_STAGE ? 4096 : 256),
                buf.readString(4096));
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var world = context.player().getServerWorld();
                var be = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (!(be instanceof MusicConsoleBlockEntity console)) {
                    LOGGER.error("[ConsoleControlPacket] 无效控制台位置: " + packet.consolePos());
                    return;
                }

                if (!ConsoleAccessControl.canControlConsole(context.player(), console)) {
                    LOGGER.error("[ConsoleControlPacket] 玩家距离过远，拒绝控制: "
                            + context.player().getName().getString());
                    return;
                }

                if (!ConsoleAccessControl.allow(context.player(), packet.action().name(), 50)) return;
                switch (packet.action()) {
                    case TOGGLE_PLAY_PAUSE -> {
                        boolean switchedToMusic = console.prepareMusicIntent();
                        if (switchedToMusic) {
                            console.startPlayback();
                        } else if (console.isPlaying()) {
                            console.pausePlayback();
                        } else if (console.canResumePlayback()) {
                            console.resumePlayback();
                        } else {
                            console.startPlayback();
                        }
                    }
                    case NEXT -> {
                        console.prepareMusicIntent();
                        console.playNext();
                    }
                    case PREVIOUS -> {
                        console.prepareMusicIntent();
                        console.playPrevious();
                    }
                    case REQUEST_RIG, RENAME_CONSOLE -> {
                        if (!(context.player().currentScreenHandler instanceof com.example.screen.MusicConsoleScreenHandler menu)
                                || !packet.consolePos().equals(menu.getConsolePos())) return;
                        if (packet.action() == Action.RENAME_CONSOLE) console.renameConsole(packet.extra());
                        ServerPlayNetworking.send(context.player(), StageRigPacket.capture(console, null));
                    }
                    case PUSH_STAGE -> {
                        if (!console.pushStage(packet.songId(),packet.extra()))
                            context.player().sendMessage(net.minecraft.text.Text.literal("地址无效或不可用，已保留原设置"),false);
                        else com.example.stagelink.ScreeningDirectory.standby(console);
                        ServerPlayNetworking.send(context.player(),StageRigPacket.capture(console,null));
                    }
                    case STANDBY -> {
                        com.example.stagelink.ShowDirectory.stop(console);
                        com.example.stagelink.ScreeningDirectory.standby(console);
                        console.stopPlayback();
                        console.pushStage("","");
                        ServerPlayNetworking.send(context.player(),StageRigPacket.standby(console));
                    }
                    case STOP -> console.stopPlayback();
                    case PLAY_SONG -> {
                        String id = packet.songId();
                        if (id == null || id.isBlank()) {
                            return;
                        }
                        console.prepareMusicIntent();
                        console.addToPlayQueue(id);
                        int idx = console.getPlayQueue().indexOf(id);
                        if (idx >= 0) {
                            console.playFromQueue(idx);
                        }
                    }
                    case ADD_TO_QUEUE -> {
                        String id = packet.songId();
                        if (id == null || id.isBlank()) {
                            return;
                        }
                        console.addToPlayQueue(id);
                    }
                    case REMOVE_FROM_QUEUE -> {
                        String raw = packet.extra();
                        if (raw == null || raw.isBlank()) {
                            return;
                        }

                        try {
                            int index = Integer.parseInt(raw);
                            console.removeFromPlayQueue(index);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    case CLEAR_QUEUE -> console.clearPlayQueue();
                    case REMOVE_SONG -> {
                        String id = packet.songId();
                        if (id == null || id.isBlank()) {
                            return;
                        }
                        console.removeImportedSong(id);
                    }
                    case RENAME_SONG -> {
                        String id = packet.songId();
                        String newName = packet.extra();
                        if (id == null || id.isBlank() || newName == null || newName.isBlank()) {
                            return;
                        }
                        console.renameImportedSong(id, newName);
                    }
                    case SEEK -> {
                        String raw = packet.extra();
                        if (raw == null || raw.isBlank()) {
                            raw = packet.songId();
                        }
                        if (raw == null || raw.isBlank()) {
                            return;
                        }

                        try {
                            int targetMs = Integer.parseInt(raw);
                            console.seekPlayback(targetMs);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    case SET_STAGE_SCREEN_URL -> {
                        String url = packet.extra();
                        console.setStageScreenUrl(url != null ? url : "");
                    }
                    case SET_STAGE_AUDIO_URL -> {
                        String url = packet.extra();
                        console.setStageAudioUrl(url != null ? url : "");
                    }
                    case SET_AUDIO_OUTPUT_MODE -> {
                        AudioOutputMode mode = AudioOutputMode.fromString(packet.extra());
                        console.setAudioOutputMode(mode);
                    }
                    case SYNC_STAGE_SCREENS -> console.applyStageScreenToNearbyScreens();
                    case SET_SCREEN_DISPLAY_MODE -> {
                        ScreenDisplayMode mode = ScreenDisplayMode.fromString(packet.extra());
                        console.setScreenDisplayMode(mode);
                    }
                    case SET_CURRENT_PLAYLIST -> {
                        String playlistId = packet.songId();
                        if (playlistId == null || playlistId.isBlank()) {
                            return;
                        }
                        console.setCurrentPlaylist(playlistId);
                    }
                    case REMOVE_PLAYLIST -> {
                        String playlistId = packet.songId();
                        if (playlistId == null || playlistId.isBlank()) {
                            return;
                        }
                        console.removePlaylist(playlistId);
                    }
                    case SHOW_STAGE_LYRICS -> {
                        com.example.stagelink.ScreeningDirectory.standby(console);
                        console.activateStageLyricsMode();
                    }
                }
            });
        });
    }

    public static void send(BlockPos consolePos, Action action) {
        send(consolePos, action, "", "");
    }

    public static void send(BlockPos consolePos, Action action, String songId) {
        send(consolePos, action, songId, "");
    }

    static boolean publishable(Action action, String songId, String extra) {
        return switch (action) {
            case PUSH_STAGE -> allowed(songId,true) && allowed(extra,false);
            case SET_STAGE_SCREEN_URL, SET_STAGE_AUDIO_URL -> allowed(extra,action==Action.SET_STAGE_SCREEN_URL);
            default -> true;
        };
    }

    private static boolean allowed(String value, boolean lyrics) {
        return value==null || value.isEmpty() || !com.example.util.SafeUrlPolicy.screen(value,4096,lyrics).isEmpty();
    }

    public static void send(BlockPos consolePos, Action action, String songId, String extra) {
        if (consolePos == null || action == null || !publishable(action,songId,extra)) {
            return;
        }
        ClientPlayNetworking.send(new ConsoleControlPacket(
                consolePos,
                action,
                songId != null ? songId : "",
                extra != null ? extra : ""));
    }
}
