package com.example;

import com.example.util.MediaDiagnostics;
import com.example.audio.ConcertAudioManager;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.block.ModBlocks;
import com.example.block.ModItems;
import com.example.network.ModPackets;
import com.example.screen.ModScreens;
import com.example.util.SafeTimeSource;
import com.example.util.SaveSafety;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MiningQwQ Speaker Mod 主初始化类 - 音乐会音频系统
 * 
 * 架构说明：
 * - 服务器权威架构：所有播放状态、配对关系由服务器保存和同步
 * - 客户端仅负责音频播放和UI交互
 * - 简化的网络同步，只传输必要状态
 * - 真实DSP声场渲染：路径追踪（soundfield.propagation）+ PCM级DSP管线（soundfield.dsp/render，双耳/混响/限幅）
 */
public class MiningQwQMod implements ModInitializer {
    public static final String MOD_ID = "miningqwq";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("MiningQwQ Speaker Mod initializing...");

        // 注册方块和方块实体
        ModBlocks.register();
        
        // 注册物品
        ModItems.register();
        
        // 注册屏幕处理器
        ModScreens.register();
        
        // 注册网络数据包
        ModPackets.register();

        // 加载网易云音源方案配置（远程 API / 账号桥接 可切换）
        try {
            NeteaseAudioSourceConfig.ensureLoaded();
            LOGGER.info("[NeteaseSource] Configuration loaded");
        } catch (Exception e) {
            LOGGER.warn("[NeteaseSource] Config load failed: {}", MediaDiagnostics.failure(e));
        }

        // 注册服务器生命周期事件
        registerServerEvents();

        LOGGER.info("MiningQwQ Speaker Mod initialized successfully!");
    }

    /**
     * 注册服务器生命周期事件。
     * <p>
     * 存档安全相关约定（详见 {@code docs/save-corruption-lessons.md}）：
     * <ul>
     *   <li>SERVER_STARTING：清除上局 suppress，允许 BE 脏写</li>
     *   <li>本地客户端 DISCONNECT / SERVER_STOPPING：立刻 suppress，禁止 markDirty</li>
     *   <li>tick：存盘窗口内 halt 音频业务，异常吞掉以免打断 server tick → 半截档</li>
     *   <li>本模组不做世界自动备份</li>
     * </ul>
     */
    private void registerServerEvents() {
        // 服务器启动时
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            // 新开服：允许脏写（上局 suppress 可能残留）
            SaveSafety.suppressDirtyWrites(false);
            com.example.block.WebScreenBatchCoordinator.reset();
            ConcertAudioManager.onServerStarting(server);
            LOGGER.info("[MiningQwQ] Server starting...");
        });

        // 服务器完全启动后
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            LOGGER.info("[MiningQwQ] Server started, initializing concert audio manager...");
            ConcertAudioManager.onServerStarted(server);
            // 自检：UtilTimeSafetyMixin 应已通过 getMeasuringTime* 触碰 SafeTimeSource
            if (SafeTimeSource.wasWrapperTouched()) {
                LOGGER.info("[SaveSafety] UtilTimeSafetyMixin active (SafeTimeSource touched)");
            } else {
                LOGGER.warn("[SaveSafety] UtilTimeSafetyMixin NOT confirmed active — "
                        + "GLFW teardown may still corrupt saves on quit");
            }
        });

        // 服务器停止时 —— 最先 suppressDirty，再做任何清理
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            LOGGER.info("[MiningQwQ] Server stopping, cleaning up...");
            try {
                SaveSafety.suppressDirtyWrites(true);
            } catch (Throwable ignored) {
            }
            try {
                com.example.network.ConsoleAccessControl.reset();
                com.example.block.WebScreenBatchCoordinator.reset();
                ConcertAudioManager.onServerStopping(server);
            } catch (Throwable t) {
                LOGGER.error("[MiningQwQ] onServerStopping failed (continuing shutdown): {}", MediaDiagnostics.failure(t));
            }
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            // 存档线程结束后仍保持 suppress，直到下次 SERVER_STARTING
            try {
                SaveSafety.suppressDirtyWrites(true);
            } catch (Throwable ignored) {
            }
            LOGGER.info("[MiningQwQ] Server stopped");
        });

        // 每tick更新（服务器端）
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            try {
                if (SaveSafety.shouldHaltGameplaySystems(server)) {
                    return;
                }
                com.example.block.WebScreenBatchCoordinator.finishAbandonedBatch();
                ConcertAudioManager.tick(server);
            } catch (Throwable t) {
                // 绝不能让模组 tick 异常打穿 server tick loop → 触发异常停服半截档
                LOGGER.error("[MiningQwQ] server tick error (swallowed): {}", MediaDiagnostics.failure(t));
            }
        });

        // 玩家加入服务器时
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            LOGGER.info("[MiningQwQ] Player {} joined", handler.getPlayer().getName().getString());
            try {
                ConcertAudioManager.onPlayerJoined(handler.getPlayer());
            } catch (Throwable t) {
                LOGGER.error("[MiningQwQ] onPlayerJoined failed: {}", MediaDiagnostics.failure(t));
            }
        });

        // 此事件会为每个远端 LAN 玩家触发，不代表集成服正在退出。
        // 真正的退档保护由本地 ClientPlayConnectionEvents.DISCONNECT、
        // SERVER_STOPPING 和 MinecraftServer shutdown mixin 提供。
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            com.example.network.ConsoleAccessControl.disconnect(handler.getPlayer());
            com.example.audio.ConcertAudioManager.withdrawSharedPlayUrls(server,handler.getPlayer().getUuid());
            LOGGER.info("[MiningQwQ] Player {} disconnected", handler.getPlayer().getName().getString());
        });
    }
}
