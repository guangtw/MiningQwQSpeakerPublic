package com.example.client;

import com.example.audio.soundfield.SoundfieldEngine;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

/** 声场调试 HUD：{@code /mqsf hud} */
public final class SoundfieldDebugHud {
    private static volatile boolean enabled;

    private SoundfieldDebugHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(SoundfieldDebugHud::render);
    }

    public static boolean toggle() {
        enabled = !enabled;
        return enabled;
    }

    private static void render(DrawContext context, RenderTickCounter tickCounter) {
        if (!enabled) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.options.hudHidden || client.getDebugHud().shouldShowDebugHud()) {
            return;
        }
        String line;
        try {
            line = SoundfieldEngine.get().debugLine();
        } catch (Throwable t) {
            line = "sf hud: " + t.getMessage();
        }
        int x = 4;
        int y = 4;
        context.fill(x - 2, y - 2, x + client.textRenderer.getWidth(line) + 4, y + 12, 0x80000000);
        context.drawTextWithShadow(client.textRenderer, line, x, y, 0xFFA0E0FF);
    }
}
