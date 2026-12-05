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

        registerWorldRenderHook();
        // P1：声场调试 HUD + /mqsf 命令 + 射线世界叠加
        try {
            SoundfieldDebugHud.register();
            SoundfieldClientCommands.register();
            SoundfieldRayDebugRenderer.register();
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[MiningQwQ] soundfield debug HUD/commands/rays unavailable: {}", t.toString());
        }
        // 尽早挂上 CEF 音频捕获（MCEF 可能稍后才 init，tick 里会重试）
        StageCefAudioBridge.get().tryRegister();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try {
                ClientConcertAudioManager.getInstance().clientTick();
                ScreenMediaProbeClient.clientTick();
                StageCefAudioBridge.get().clientTick();
            } catch (Throwable t) {
                // 渲染线程钩子：绝不能让模组 tick 异常打穿客户端主循环（历史：OcclusionTracker NPE 崩溃 → 退档半截）
                MiningQwQMod.LOGGER.error("[MiningQwQ] client tick error (swallowed): {}", t.toString());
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

        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> client.execute(() -> {
                    ClientConcertAudioManager.getInstance().stopAll();
                    StageCefAudioBridge.get().tryRegister();
                }));

        ClientPlayConnectionEvents.DISCONNECT
                .register((handler, client) -> {
                    // 单机退档：在任何 stop/音频清理之前先禁止 BE 脏写，缩短半截档窗口
                    // （见 docs/save-corruption-lessons.md §3.2 / §3.3）
                    try {
                        if (client != null && (client.isInSingleplayer() || client.getServer() != null)) {
                            SaveSafety.suppressDirtyWrites(true);
                        }
                    } catch (Throwable ignored) {
                    }
                    StagePlaybackPresenter.cancelNavigationClock();
                    // 音频清理移到独立 daemon 线程：渲染线程绝不在断开清理中阻塞
                    // （历史炸档：渲染线程在 stopAll→endSession 等 pipeline 监视器，音频线程持锁卡在
                    //  SourceDataLine.write() → 画面冻结 → 强杀 → 半截档/空世界）。
                    // 语义与原 client.execute 一致：音频立即停（sessionOpen 同步置 false），
                    // GL 资源 release() 内部已按线程自动调度到渲染线程。
                    Thread cleanup = new Thread(() -> {
                        try {
                            MiningQwQMod.LOGGER.info("[QuitGuard] cleanup start (audio on bg thread)");
                            try {
                                ClientConcertAudioManager.getInstance().stopAll();
                                MiningQwQMod.LOGGER.info("[QuitGuard] stopAll done");
                            } catch (Throwable t) {
                                MiningQwQMod.LOGGER.info("[QuitGuard] stopAll failed: " + t);
                            }
                            try {
                                SoundfieldEngine.get().endAllSessions();
                                MiningQwQMod.LOGGER.info("[QuitGuard] endSession done");
                            } catch (Throwable t) {
                                MiningQwQMod.LOGGER.info("[QuitGuard] endSession failed: " + t);
                            }
                            try {
                                StageCefAudioBridge.get().stopAll();
                                MiningQwQMod.LOGGER.info("[QuitGuard] bridge.stopAll done");
                            } catch (Throwable t) {
                                MiningQwQMod.LOGGER.info("[QuitGuard] bridge.stopAll failed: " + t);
                            }
                            try {
                                StagePresentationDelay.get().release();
                                MiningQwQMod.LOGGER.info("[QuitGuard] release done");
                            } catch (Throwable t) {
                                MiningQwQMod.LOGGER.info("[QuitGuard] release failed: " + t);
                            }
                            MiningQwQMod.LOGGER.info("[QuitGuard] cleanup done");
                        } catch (Throwable t) {
                            MiningQwQMod.LOGGER.info("[QuitGuard] cleanup fatal: " + t);
                        }
                    }, "MiningQwQ-QuitCleanup");
                    cleanup.setDaemon(true);
                    cleanup.start();
                });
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
                    MiningQwQMod.LOGGER.error("[MiningQwQ] render hook error (swallowed): {}", t.toString());
                }
            });
            MiningQwQMod.LOGGER.info("[MiningQwQ] Registered render hook via WorldRenderEvents.START");
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[MiningQwQ] Failed to register render hook, falling back to END_CLIENT_TICK.", t);
            ClientTickEvents.END_CLIENT_TICK.register(client -> ClientConcertAudioManager.getInstance().renderTick());
        }
    }

    private void registerClientPacketHandlers() {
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
                    .execute(() -> context.client().setScreen(new RemoteConsolePickerScreen(packet.consoles())));
        });
    }
}
