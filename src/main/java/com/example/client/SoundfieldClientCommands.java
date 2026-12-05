package com.example.client;

import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.debug.RayDebugFlags;
import com.example.audio.soundfield.debug.RayDebugSnapshot;
import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.text.Text;

/** 调试与本地性能档：{@code /mqsf hud | info | rays | performance ...}。 */
public final class SoundfieldClientCommands {
    private SoundfieldClientCommands() {
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));
    }

    private static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommandManager.literal("mqsf")
                .then(ClientCommandManager.literal("hud")
                        .executes(ctx -> {
                            boolean on = SoundfieldDebugHud.toggle();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] soundfield HUD " + (on ? "ON" : "OFF")));
                            return 1;
                        }))
                .then(ClientCommandManager.literal("info")
                        .executes(ctx -> {
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] " + SoundfieldEngine.get().debugLine()));
                            return 1;
                        }))
                .then(ClientCommandManager.literal("performance")
                        .executes(ctx -> setPerformanceMode(ctx.getSource(), ClientPerformanceConfig.mode().next()))
                        .then(ClientCommandManager.literal("balanced")
                                .executes(ctx -> setPerformanceMode(ctx.getSource(), ClientPerformanceMode.BALANCED)))
                        .then(ClientCommandManager.literal("fast")
                                .executes(ctx -> setPerformanceMode(ctx.getSource(), ClientPerformanceMode.PERFORMANCE)))
                        .then(ClientCommandManager.literal("ultra")
                                .executes(ctx -> setPerformanceMode(ctx.getSource(), ClientPerformanceMode.ULTRA)))
                        .then(ClientCommandManager.literal("quality")
                                .executes(ctx -> setPerformanceMode(ctx.getSource(), ClientPerformanceMode.QUALITY)))
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] client performance: "
                                            + ClientPerformanceConfig.mode().displayName()));
                            return 1;
                        })))
                .then(ClientCommandManager.literal("rays")
                        .executes(ctx -> {
                            boolean on = RayDebugFlags.toggle();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] soundfield rays " + (on ? "ON" : "OFF")
                                            + " (" + RayDebugFlags.getDensity().name().toLowerCase() + ")"));
                            if (!on) {
                                SoundfieldEngine.get().clearRayDebug();
                            }
                            return 1;
                        })
                        .then(ClientCommandManager.literal("on").executes(ctx -> {
                            RayDebugFlags.setEnabled(true);
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] soundfield rays ON ("
                                            + RayDebugFlags.getDensity().name().toLowerCase() + ")"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("off").executes(ctx -> {
                            RayDebugFlags.setEnabled(false);
                            SoundfieldEngine.get().clearRayDebug();
                            ctx.getSource().sendFeedback(Text.literal("[MiningQwQ] soundfield rays OFF"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("sparse").executes(ctx -> {
                            RayDebugFlags.setDensity(RayDebugFlags.Density.SPARSE);
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] soundfield rays density SPARSE"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("full").executes(ctx -> {
                            RayDebugFlags.setDensity(RayDebugFlags.Density.FULL);
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] soundfield rays density FULL"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            RayDebugSnapshot s = SoundfieldEngine.get().rayDebugSnapshot();
                            int n = s != null ? s.size() : 0;
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[MiningQwQ] rays: " + (RayDebugFlags.isEnabled() ? "ON" : "OFF")
                                            + " " + RayDebugFlags.getDensity().name().toLowerCase()
                                            + " segs=" + n));
                            return 1;
                        }))
                ));
    }

    private static int setPerformanceMode(FabricClientCommandSource source, ClientPerformanceMode mode) {
        ClientPerformanceConfig.setMode(mode);
        StageBrowserHub.applyPerformanceMode();
        SoundfieldEngine.get().onPerformanceModeChanged();
        source.sendFeedback(Text.literal("[MiningQwQ] client performance: " + mode.displayName()));
        return 1;
    }
}
