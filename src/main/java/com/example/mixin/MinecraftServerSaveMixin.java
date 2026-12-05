package com.example.mixin;

import com.example.util.SaveSafety;
import com.example.util.WorldSaveMutex;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 存盘流水线核心 mixin（详见 {@code docs/save-corruption-lessons.md}）：
 * <ul>
 *   <li>包住 {@code saveAll} + {@code save} + {@code shutdown}（不是 {@code stop}）</li>
 *   <li>1.21.4 退档「Saving worlds」走 {@code shutdown → save}，<b>不经过</b> {@code saveAll}</li>
 *   <li>集成服强制 flush=true，避免异步 region 写与退档同步写并发</li>
 *   <li>{@link WorldSaveMutex} 单飞；{@link SaveSafety} 窗口禁止模组 markDirty</li>
 *   <li>日志：{@code saveAll/save done|FAILED}、{@code shutdown ENTER/EXIT}，便于对照「All chunks are saved」</li>
 * </ul>
 */
@Mixin(MinecraftServer.class)
public class MinecraftServerSaveMixin {

    private static final Logger LOGGER = LoggerFactory.getLogger(MinecraftServerSaveMixin.class);

    @WrapMethod(method = "saveAll")
    private boolean miningqwq$wrapSaveAll(
            boolean suppressLogs, boolean flush, boolean force, Operation<Boolean> original) {
        final boolean effectiveFlush = flush
                || ((Object) this) instanceof IntegratedServer;
        return WorldSaveMutex.callExclusive("saveAll", () -> {
            SaveSafety.enterWorldSave("saveAll");
            long t0 = System.nanoTime();
            try {
                boolean ok = original.call(suppressLogs, effectiveFlush, force);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                LOGGER.info("[SaveSafety] saveAll done flush=" + effectiveFlush
                        + " force=" + force + " ok=" + ok + " ms=" + ms);
                return ok;
            } catch (Throwable t) {
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                LOGGER.info("[SaveSafety] saveAll FAILED after " + ms + "ms: " + t);
                LOGGER.error("[SaveSafety] saveAll FAILED after ", t);
                throw t;
            } finally {
                SaveSafety.exitWorldSave("saveAll");
            }
        });
    }

    /**
     * shutdown 与部分路径直接调 {@code save}；与 saveAll 共用可重入锁。
     */
    @WrapMethod(method = "save")
    private boolean miningqwq$wrapSave(
            boolean suppressLogs, boolean flush, boolean force, Operation<Boolean> original) {
        final boolean effectiveFlush = flush
                || ((Object) this) instanceof IntegratedServer;
        return WorldSaveMutex.callExclusive("save", () -> {
            SaveSafety.enterWorldSave("save");
            long t0 = System.nanoTime();
            try {
                boolean ok = original.call(suppressLogs, effectiveFlush, force);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                // save 常被 saveAll 嵌套调用；只在最外层（depth 将回落到 0 前的一层）也打日志便于对照
                LOGGER.info("[SaveSafety] save done flush=" + effectiveFlush
                        + " force=" + force + " ok=" + ok + " ms=" + ms);
                return ok;
            } catch (Throwable t) {
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                LOGGER.info("[SaveSafety] save FAILED after " + ms + "ms: " + t);
                LOGGER.error("[SaveSafety] save FAILED after ", t);
                throw t;
            } finally {
                SaveSafety.exitWorldSave("save");
            }
        });
    }

    /** 真正执行「Saving players / Saving worlds」的方法（不是 stop）。 */
    @WrapMethod(method = "shutdown")
    private void miningqwq$wrapShutdown(Operation<Void> original) {
        SaveSafety.suppressDirtyWrites(true);
        SaveSafety.enterWorldSave("shutdown");
        try {
            LOGGER.info("[SaveSafety] shutdown ENTER");
            original.call();
        } finally {
            SaveSafety.exitWorldSave("shutdown");
            SaveSafety.suppressDirtyWrites(true);
            LOGGER.info("[SaveSafety] shutdown EXIT");
        }
    }

    /**
     * stop() 只置 running=false，仍尽早 suppress，缩短断开到 shutdown 之间的脏写窗口。
     */
    @Inject(method = "stop", at = @At("HEAD"))
    private void miningqwq$onStopHead(boolean joinThreads, CallbackInfo ci) {
        SaveSafety.suppressDirtyWrites(true);
    }
}
