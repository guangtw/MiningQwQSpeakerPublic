package com.example.client;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.ClientConcertAudioManager;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.StageCefAudioBridge;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.block.ModBlocks;
import com.example.util.SaveSafety;
import com.example.client.render.LineArrayModelPlugin;
import com.example.client.render.StagePresentationDelay;
import com.example.client.render.WebScreenBlockEntityRenderer;
import com.example.network.AudioStatePacket;
import com.example.network.StageLyricsSyncPacket;
import com.example.network.StagePlaybackSyncPacket;
import com.example.client.StageLyricsPresenter;
import com.example.network.ScreenInputPacket;
import com.example.network.SongListUpdatePacket;
import com.example.network.SpeakerPlayPacket;
import com.example.network.StopSpeakerPacket;
import com.example.network.UpdateSpeakerSettingsPacket;
import com.example.network.RemoteConsoleListPacket;
import com.example.network.PlaylistImportProgressPacket;
import com.example.network.ConsoleQueueStatePacket;
import com.example.network.WorldLibrarySnapshotPacket;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.screen.ModScreens;
import com.example.screen.MusicConsoleScreen;
import com.example.screen.RemoteConsolePickerScreen;
import com.example.screen.SpeakerScreen;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.gui.screen.ingame.HandledScreens;

import java.util.Objects;

/**
 * 客户端初始化器 - 音乐会音频系统
 */
public class ClientModInitializer implements net.fabricmc.api.ClientModInitializer {

    @Override
    public void onInitializeClient() {
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((player,world,hand,hit)->{
            if (world.isClient() && !player.isSpectator()) {
                var held=player.getStackInHand(hand);
                var pos=hit.getBlockPos();
                var block=world.getBlockState(pos).getBlock();
                boolean mic=held.isOf(com.example.block.ModItems.MICROPHONE)
                        || held.isEmpty() && player.getOffHandStack().isOf(com.example.block.ModItems.MICROPHONE);
                if (mic && block instanceof com.example.block.MusicConsoleBlock ||
                        (mic || held.isEmpty() && !player.isSneaking()) &&
                        (block==com.example.block.ModBlocks.MIC_MIXER || block==com.example.block.ModBlocks.MIC_RECEIVER ||
                                block==com.example.block.ModBlocks.MIC_STAND)) {
                    com.example.screen.MusicConsoleScreen.openMicrophones(pos);
                    return net.minecraft.util.ActionResult.FAIL;
                }
            }
            if(world.isClient() && player.getStackInHand(hand).isOf(com.example.block.ModItems.REMOTE_CONTROLLER)) {
                var pos=hit.getBlockPos();
                var block=world.getBlockState(pos).getBlock();
                if (block instanceof com.example.block.StageLampBlock) {
                    com.example.screen.MusicConsoleScreen.openStage(pos,pos,true);
                    return net.minecraft.util.ActionResult.FAIL;
                }
                if (player.isSneaking() && block instanceof com.example.block.MusicConsoleBlock) {
                    RemoteConsolePickerScreen.pin(pos);
                    player.sendMessage(net.minecraft.text.Text.literal("已置顶控制台 "+pos.toShortString()),true);
                    return net.minecraft.util.ActionResult.FAIL;
                }
            }
            return net.minecraft.util.ActionResult.PASS;
        });
        try {
            NeteaseAudioSourceConfig.ensureLoaded();
            ClientPerformanceConfig.ensureLoaded();
        } catch (Exception ignored) {
        }

        HandledScreens.register(ModScreens.MUSIC_CONSOLE_SCREEN_HANDLER, MusicConsoleScreen::new);
        HandledScreens.register(ModScreens.REMOTE_CONSOLE_SCREEN_HANDLER, MusicConsoleScreen::new);
        HandledScreens.register(ModScreens.SPEAKER_SCREEN_HANDLER, SpeakerScreen::new);
        com.example.client.render.field.FieldRenderers.register();
        registerWebScreenRenderer();
        LineArrayModelPlugin.register();
        registerClientPacketHandlers();
        com.example.network.SharedPlayUrlPacket.registerClient();

        registerWorldRenderHook();
        // P1：声场调试 HUD + /mqsf 命令 + 射线世界叠加
        try {
            SoundfieldDebugHud.register();
            SoundfieldClientCommands.register();
            SoundfieldRayDebugRenderer.register();
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[MiningQwQ] soundfield debug HUD/commands/rays unavailable: {}", t.getClass().getSimpleName());
        }
        // 尽早挂上 CEF 音频捕获（MCEF 可能稍后才 init，tick 里会重试）
        StageCefAudioBridge.get().tryRegister();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try {
                BrowserRetirement.drain();
                ClientConcertAudioManager.getInstance().clientTick();
                ScreenMediaProbeClient.clientTick();
                StageCefAudioBridge.get().clientTick();
            } catch (Throwable t) {
                // 渲染线程钩子：绝不能让模组 tick 异常打穿客户端主循环（历史：OcclusionTracker NPE 崩溃 → 退档半截）
                MiningQwQMod.LOGGER.error("[MiningQwQ] client tick error (swallowed): {}", t.getClass().getSimpleName());
            }
            // 不在远程操控界面时，仅在仍占焦点时释放（防每 tick 刷 setFocus(false)）
            try {
                boolean onRemote = client.currentScreen instanceof com.example.screen.StagePreviewScreen;
                if (!onRemote && StageBrowserHub.isInteractiveFocus()) {
                    StageBrowserHub.setInteractiveFocus(false);
                }
            } catch (Throwable ignored) {
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            synchronized (this) {
                activeConnection = handler;
                ClientConcertAudioManager.getInstance().stopAll();
            }
            client.execute(() -> {
                if (activeConnection != handler) return;
                clearWorldPresentation();
                StageCefAudioBridge.get().tryRegister();
            });
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            synchronized (this) {
                if (activeConnection != handler) return;
                activeConnection = null;
                if (client.isInSingleplayer() || client.getServer() != null) {
                    SaveSafety.suppressDirtyWrites(true);
                }
                ClientConcertAudioManager.getInstance().stopAll();
                StageCefAudioBridge.get().stopAll();
                com.example.network.SharedPlayUrlPacket.disconnectClient();
            }
            client.execute(() -> {
                if (activeConnection == null) clearWorldPresentation();
            });
        });
    }

    private volatile Object activeConnection;

    private static void clearWorldPresentation() {
        StagePlaybackDirector.arm(null);
        StagePlaybackPresenter.cancelNavigationClock();
        StageLyricsPresenter.clear();
        ScreenMediaProbeClient.clear();
        StageBrowserHub.closeWorldSession();
        AlbumArtCache.getInstance().clear();
        StageColors.clear();
        StagePresentationDelay.get().release();
        com.example.client.render.field.FieldRenderers.releaseWorldBuffers();
    }

    private void registerWebScreenRenderer() {
        try {
            BlockEntityRendererRegistry.register(ModBlocks.WEB_SCREEN_BLOCK_ENTITY, WebScreenBlockEntityRenderer::new);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn(
                    "[MiningQwQ] Failed to register dynamic block entity renderer(s). Feature disabled for this session.",
                    t);
        }
    }

    private void registerWorldRenderHook() {
        try {
            WorldRenderEvents.START.register(context -> {
                try {
                    ClientConcertAudioManager.getInstance().renderTick();
                    // 在世界渲染开始时捕获一帧 CEF 贴图，供巨幕延迟采样
                    StagePresentationDelay.get().captureFromStageBrowserIfNeeded();
                } catch (Throwable t) {
                    // 渲染线程钩子：异常不允许打穿渲染主循环
                    MiningQwQMod.LOGGER.error("[MiningQwQ] render hook error (swallowed): {}", t.getClass().getSimpleName());
                }
            });
            WorldRenderEvents.AFTER_ENTITIES.register(context -> {
                try {
                    com.example.stagelink.ScreeningClient.beforeTiles();
                } catch (RuntimeException | LinkageError failure) {
                    MiningQwQMod.LOGGER.warn("[StageLink] Video upload deferred ({})",failure.getClass().getSimpleName());
                }
            });
            MiningQwQMod.LOGGER.info("[MiningQwQ] Registered render hook via WorldRenderEvents.START");
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[MiningQwQ] Failed to register render hook, falling back to END_CLIENT_TICK.", t);
            ClientTickEvents.END_CLIENT_TICK.register(client -> ClientConcertAudioManager.getInstance().renderTick());
        }
    }

    private void registerClientPacketHandlers() {
        com.example.stagelink.StageClient.register();
        ClientPlayNetworking.registerGlobalReceiver(com.example.network.StageArtPacket.ID,(packet,context) ->
                context.client().execute(() -> StageColors.track(packet.console().asLong(),packet.url())));
        ScreenInputPacket.registerClientHandler();

        ClientPlayNetworking.registerGlobalReceiver(SpeakerPlayPacket.PACKET_ID, (packet, context) -> {
            long packetReceivedAtLocalMs = System.currentTimeMillis();
            context.client().execute(() -> ClientConcertAudioManager.getInstance().playSpeaker(
                    packet.consolePos(),
                    packet.speakerPos(),
                    packet.audioSource(),
                    packet.sourceUrl(),
                    packet.scheduledStartTime(),
                    packet.timelineStartTime(),
                    packet.packetSentTime(),
                    packetReceivedAtLocalMs,
                    packet.syncEpoch(),
                    packet.syncGroupSize(),
                    packet.volume(),
                    packet.pitch(),
                    packet.range(),
                    packet.getSoundProfile(),
                    packet.getChannelMode()));
        });

        ClientPlayNetworking.registerGlobalReceiver(StopSpeakerPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> ClientConcertAudioManager.getInstance().stopSpeaker(packet.speakerPos()));
        });

        ClientPlayNetworking.registerGlobalReceiver(UpdateSpeakerSettingsPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> ClientConcertAudioManager.getInstance().updateSpeakerSettings(
                    packet.speakerPos(),
                    packet.volume(),
                    packet.pitch(),
                    packet.range(),
                    packet.getSoundProfile(),
                    packet.getChannelMode()));
        });

        ClientPlayNetworking.registerGlobalReceiver(AudioStatePacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> {
                // 先写回客户端控制台 BE，播放页 UI 依赖这里的 isPlaying/sourceUrl/进度
                com.example.block.MusicConsoleBlockEntity consoleBe = null;
                if (context.client().world != null) {
                    var be = LoadedWorldAccess.getBlockEntity(context.client().world, packet.consolePos());
                    if (be instanceof com.example.block.MusicConsoleBlockEntity console) {
                        consoleBe = console;
                        console.applyClientAudioState(
                                packet.audioSource(),
                                packet.sourceUrl(),
                                packet.startTime(),
                                packet.totalDuration(),
                                packet.progress(),
                                packet.serverTimestamp(),
                                packet.state());
                    }
                }

                switch (packet.state()) {
                    case PLAYING -> ClientConcertAudioManager.getInstance().onServerPlayingState(
                            packet.audioSource(),
                            packet.startTime(),
                            packet.progress(),
                            packet.serverTimestamp());
                    case PAUSED -> ClientConcertAudioManager.getInstance().pauseConsole(packet.consolePos());
                    case STOPPED -> ClientConcertAudioManager.getInstance().stopConsole(packet.consolePos());
                    case LOADING -> ClientConcertAudioManager.getInstance().stopConsole(packet.consolePos());
                }

                // 歌词模式兜底：S2C 歌词包丢失或中途进房时，随播放态刷新巨幕歌词
                if (consoleBe != null) {
                    StageLyricsPresenter.onLocalAudioStateHint(packet.consolePos(), consoleBe);
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(StageLyricsSyncPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> StageLyricsPresenter.onServerSync(packet));
        });
        ClientPlayNetworking.registerGlobalReceiver(StagePlaybackSyncPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> StagePlaybackPresenter.onServerSync(packet));
        });

        ClientPlayNetworking.registerGlobalReceiver(SongListUpdatePacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> {
                if (context.client().player != null
                        && context.client().player.currentScreenHandler instanceof MusicConsoleScreenHandler handler) {
                    if (Objects.equals(packet.consolePos(), handler.getConsolePos())) {
                        handler.updateSongList(packet);
                    }
                }

                if (context.client().currentScreen instanceof MusicConsoleScreen screen) {
                    MusicConsoleScreenHandler handler = screen.getScreenHandler();
                    if (Objects.equals(packet.consolePos(), handler.getConsolePos())) {
                        handler.updateSongList(packet);
                        screen.onSongListUpdate(packet);
                    }
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(WorldLibrarySnapshotPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> {
                if (context.client().player != null
                        && context.client().player.currentScreenHandler instanceof MusicConsoleScreenHandler handler
                        && Objects.equals(packet.consolePos(), handler.getConsolePos())) {
                    handler.updateWorldLibrary(packet);
                }
                if (context.client().currentScreen instanceof MusicConsoleScreen screen
                        && Objects.equals(packet.consolePos(), screen.getScreenHandler().getConsolePos())) {
                    screen.getScreenHandler().updateWorldLibrary(packet);
                    screen.onPlatformStateUpdated();
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(com.example.network.StageRigPacket.PACKET_ID, (packet, context) ->
                context.client().execute(() -> {
                    if (context.client().player != null
                            && context.client().player.currentScreenHandler instanceof MusicConsoleScreenHandler handler
                            && Objects.equals(packet.pos(), handler.getConsolePos())) handler.updateRig(packet);
                }));

        ClientPlayNetworking.registerGlobalReceiver(ConsoleQueueStatePacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> {
                if (context.client().player != null
                        && context.client().player.currentScreenHandler instanceof MusicConsoleScreenHandler handler
                        && Objects.equals(packet.consolePos(), handler.getConsolePos())) {
                    handler.updateQueueState(packet);
                }
                if (context.client().currentScreen instanceof MusicConsoleScreen screen
                        && Objects.equals(packet.consolePos(), screen.getScreenHandler().getConsolePos())) {
                    screen.getScreenHandler().updateQueueState(packet);
                    screen.onPlatformStateUpdated();
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(PlaylistImportProgressPacket.PACKET_ID, (packet, context) -> {
            context.client().execute(() -> {
                if (context.client().currentScreen instanceof MusicConsoleScreen screen) {
                    screen.onPlaylistImportProgress(packet);
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(RemoteConsoleListPacket.PACKET_ID, (packet, context) -> {
            context.client()
                    .execute(() -> RemoteConsolePickerScreen.open(packet.consoles()));
        });
    }
}
