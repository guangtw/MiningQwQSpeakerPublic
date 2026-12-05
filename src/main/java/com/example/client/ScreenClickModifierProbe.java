package com.example.client;

import com.example.block.WebScreenBlockEntity.InteractionKind;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * 仅在客户端存在的修饰键检测工具：
 * - Ctrl + 右键：拖拽
 * - Shift + 右键：右键菜单
 * - 其他：普通点击
 */
@Environment(EnvType.CLIENT)
public final class ScreenClickModifierProbe {

    private ScreenClickModifierProbe() {
    }

    public static InteractionKind detect() {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.getWindow() == null) {
                return InteractionKind.CLICK;
            }
            long window = client.getWindow().getHandle();
            if (window == 0L) {
                return InteractionKind.CLICK;
            }

            boolean shift = InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_LEFT_SHIFT)
                    || InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
            boolean ctrl = InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_LEFT_CONTROL)
                    || InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
            if (ctrl) {
                return InteractionKind.DRAG;
            }
            if (shift) {
                return InteractionKind.CONTEXT_MENU;
            }
            return InteractionKind.CLICK;
        } catch (Throwable t) {
            return InteractionKind.CLICK;
        }
    }
}
