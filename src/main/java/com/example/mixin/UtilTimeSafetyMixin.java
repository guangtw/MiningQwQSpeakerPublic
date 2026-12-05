package com.example.mixin;

import com.example.util.SafeTimeSource;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 防止集成服在客户端已销毁 GLFW 后，{@code Util.getMeasuringTimeNano()} 再调
 * {@code GLFW.glfwGetTime()} 抛 NPE，导致 tick / <b>Saving worlds</b> 整段失败 → 半截档/空世界。
 * <p>
 * 日志复现（2026-08-07_23.57.32）：
 * <pre>
 * Render thread: Stopping!
 * Server thread: NPE at GLFW.glfwGetTime → Exception in server tick
 * Server thread: Exception stopping the server (same NPE during save)
 * </pre>
 * 逻辑委托 {@link SafeTimeSource}（JVM 单测可注入 NPE 故障）。
 * 与「强制 flush / 禁 markDirty」互补；经验见 {@code docs/save-corruption-lessons.md} §3.3。
 */
@Mixin(Util.class)
public class UtilTimeSafetyMixin {

    @WrapMethod(method = "getMeasuringTimeNano")
    private static long miningqwq$safeMeasuringTimeNano(Operation<Long> original) {
        return SafeTimeSource.measureNano(() -> original.call());
    }

    @WrapMethod(method = "getMeasuringTimeMs")
    private static long miningqwq$safeMeasuringTimeMs(Operation<Long> original) {
        return SafeTimeSource.measureMs(() -> original.call());
    }
}
