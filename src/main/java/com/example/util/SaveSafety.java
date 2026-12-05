package com.example.util;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 存档安全：任何世界写盘窗口内禁止本模组 BE {@code markDirty}。
 * <p>
 * <b>标准流水线（本模组防炸档，不含备份）</b>
 * <ol>
 *   <li>集成服 save/saveAll → flush=true（串行落盘）</li>
 *   <li>Mixin 包住 saveAll + save + shutdown（勿把 stop 当存盘窗口）</li>
 *   <li>本类：存盘/关服禁止 markDirty 与业务 tick</li>
 *   <li>UtilTimeSafety：客户端 teardown 不抛死 server 存盘</li>
 *   <li>（不做）自动备份 — 交给专用备份模组</li>
 *   <li>{@link WorldSaveMutex} save 单飞</li>
 * </ol>
 * <b>禁止再做：</b>flush 时强行放宽 {@code ServerChunkLoadingManager} 过滤 / 强存纯 ProtoChunk
 * （对齐旧 MC-224729 的实验在 1.21.4 导致地表 section 全 air → 进档虚空；已删除该 mixin）。
 * <p>
 * 完整因果链、日志判读、验证协议见 {@code docs/save-corruption-lessons.md}。
 * 历史炸档主因：每秒同步/关服清理与 Saving worlds 抢写 region；GLFW 先拆 → NPE 半截档。
 */
public final class SaveSafety {
    private static final Logger LOGGER = LoggerFactory.getLogger(SaveSafety.class);
    private static volatile boolean forceSuppressDirty;
    /** 嵌套 saveAll 计数（enter/exit 配对，exit 在 finally） */
    private static final AtomicInteger saveWindowDepth = new AtomicInteger();
    private static volatile long suppressSinceMs;

    private SaveSafety() {
    }

    /** 关服/退档：强制禁止脏写，直到下次 SERVER_STARTING 关闭 */
    public static void suppressDirtyWrites(boolean on) {
        forceSuppressDirty = on;
        if (on) {
            suppressSinceMs = System.currentTimeMillis();
            LOGGER.info("[SaveSafety] dirty writes SUPPRESSED (shutdown/disconnect)");
        } else {
            suppressSinceMs = 0L;
            // 不强制清 saveWindowDepth：若仍在 saveAll 内由 Guard finally 归零
        }
    }

    /** {@link net.minecraft.server.MinecraftServer#saveAll} 进入（或测试模拟） */
    public static void enterWorldSave(String reason) {
        int d = saveWindowDepth.incrementAndGet();
        if (d == 1) {
            LOGGER.info("[SaveSafety] world-save window OPEN (" + reason + ")");
        }
    }

    /** {@link net.minecraft.server.MinecraftServer#saveAll} 离开（finally） */
    public static void exitWorldSave(String reason) {
        int d = saveWindowDepth.decrementAndGet();
        if (d <= 0) {
            saveWindowDepth.set(0);
            LOGGER.info("[SaveSafety] world-save window CLOSE (" + reason + ")");
        }
    }

    public static boolean isSuppressing() {
        return forceSuppressDirty || saveWindowDepth.get() > 0;
    }

    public static boolean isInWorldSaveWindow() {
        return saveWindowDepth.get() > 0;
    }

    /**
     * 是否允许本模组方块实体进入脏队列（进而写 region）。
     * 客户端 BE 的 markDirty 不写盘，允许通过（部分 UI 逻辑依赖）。
     * {@code world == null} 时仅看 suppress/save 窗口（单测与无世界上下文）。
     */
    public static boolean isDirtyWriteAllowed(World world) {
        if (forceSuppressDirty || saveWindowDepth.get() > 0) {
            return false;
        }
        if (world == null) {
            return true;
        }
        if (world.isClient()) {
            return true;
        }
        MinecraftServer server = world.getServer();
        if (server == null) {
            return false;
        }
        try {
            if (server.isStopping() || !server.isRunning()) {
                return false;
            }
            // Yarn: isSaving() — ESC 暂停存盘 / autosave 期间也为 true
            if (server.isSaving()) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        return true;
    }

    /** 音频/tick 逻辑是否应立刻停手（关服或存盘中） */
    public static boolean shouldHaltGameplaySystems(MinecraftServer server) {
        if (forceSuppressDirty || saveWindowDepth.get() > 0) {
            return true;
        }
        if (server == null) {
            return true;
        }
        try {
            return server.isStopping() || !server.isRunning() || server.isSaving();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Test isolation only — clears suppress + save depth.
     * Not for production gameplay paths.
     */
    public static void resetForTests() {
        forceSuppressDirty = false;
        suppressSinceMs = 0L;
        saveWindowDepth.set(0);
        WorldSaveMutex.resetForTests();
    }
}
