package com.example.mixin;

import net.minecraft.server.integrated.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * 消除 1.21.4 原版集成服保存竞态（历史炸档根因之一）：
 * <p>
 * 原版多处 {@code saveAll(..., flush=false, ...)}（ESC 暂停、autosave）表示
 * <strong>异步写 region</strong>——方法返回时 IO 线程可能仍在写盘。
 * 紧接着再做同步存盘（退出 {@code shutdown → save(false, true, false)}）会
 * <strong>并发写同一 .mca</strong>，导致 region 表损坏 → 重进空世界/虚空。
 * <p>
 * 1.21.4 {@link IntegratedServer} 覆写了 {@code saveAll}；tick ESC 与
 * {@code MinecraftServer.runAutosave} 虚调用都走这里的 {@code super.saveAll}。
 * 在此强制 flush=true，使集成服每一次 saveAll 都同步落盘后再返回。
 * <p>
 * <b>Mixin 目标类必须是 IntegratedServer.saveAll → MinecraftServer.saveAll：</b>
 * 若写成 tick 内 redirect {@code MinecraftServer.saveAll}，字节码实际是
 * {@code invokevirtual IntegratedServer.saveAll} → 0 target → 启动 Bootstrap 即崩。
 * 经验全文见 {@code docs/save-corruption-lessons.md}。
 */
@Mixin(IntegratedServer.class)
public class IntegratedServerSaveFlushMixin {

    /**
     * IntegratedServer.saveAll → super.saveAll 的第二个参数 flush 强制为 true。
     * index: 0=suppressLogs, 1=flush, 2=force
     */
    @ModifyArg(
            method = "saveAll(ZZZ)Z",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;saveAll(ZZZ)Z"
            ),
            index = 1
    )
    private boolean miningqwq$forceFlushOnIntegratedSaveAll(boolean flush) {
        return true;
    }
}
