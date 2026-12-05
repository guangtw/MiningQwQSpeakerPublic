package com.example.client;

import org.lwjgl.glfw.GLFW;
import org.jetbrains.annotations.Nullable;

/**
 * GLFW 键码 → Windows VK（MCEF/JCEF 常用）与 DOM key 名。
 * Esc 刻意不映射（由 GUI 独占关闭）。
 */
public final class CefInputMapper {

    private CefInputMapper() {
    }

    /**
     * 将 GLFW keyCode 映射为 Windows Virtual-Key（0x00–0xFF 段）。
     * 无法映射时返回原 GLFW 码（尽力而为）。
     */
    public static int glfwToWindowsVk(int glfwKey) {
        // A–Z
        if (glfwKey >= GLFW.GLFW_KEY_A && glfwKey <= GLFW.GLFW_KEY_Z) {
            return glfwKey; // GLFW_KEY_A=65 == VK_A
        }
        // 0–9 主键盘
        if (glfwKey >= GLFW.GLFW_KEY_0 && glfwKey <= GLFW.GLFW_KEY_9) {
            return glfwKey; // VK_0..9
        }
        // 小键盘数字
        if (glfwKey >= GLFW.GLFW_KEY_KP_0 && glfwKey <= GLFW.GLFW_KEY_KP_9) {
            return 0x60 + (glfwKey - GLFW.GLFW_KEY_KP_0); // VK_NUMPAD0
        }
        return switch (glfwKey) {
            case GLFW.GLFW_KEY_SPACE -> 0x20;
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> 0x0D;
            case GLFW.GLFW_KEY_TAB -> 0x09;
            case GLFW.GLFW_KEY_BACKSPACE -> 0x08;
            case GLFW.GLFW_KEY_DELETE -> 0x2E;
            case GLFW.GLFW_KEY_INSERT -> 0x2D;
            case GLFW.GLFW_KEY_HOME -> 0x24;
            case GLFW.GLFW_KEY_END -> 0x23;
            case GLFW.GLFW_KEY_PAGE_UP -> 0x21;
            case GLFW.GLFW_KEY_PAGE_DOWN -> 0x22;
            case GLFW.GLFW_KEY_LEFT -> 0x25;
            case GLFW.GLFW_KEY_UP -> 0x26;
            case GLFW.GLFW_KEY_RIGHT -> 0x27;
            case GLFW.GLFW_KEY_DOWN -> 0x28;
            case GLFW.GLFW_KEY_LEFT_SHIFT, GLFW.GLFW_KEY_RIGHT_SHIFT -> 0x10;
            case GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL -> 0x11;
            case GLFW.GLFW_KEY_LEFT_ALT, GLFW.GLFW_KEY_RIGHT_ALT -> 0x12;
            case GLFW.GLFW_KEY_CAPS_LOCK -> 0x14;
            case GLFW.GLFW_KEY_F1 -> 0x70;
            case GLFW.GLFW_KEY_F2 -> 0x71;
            case GLFW.GLFW_KEY_F3 -> 0x72;
            case GLFW.GLFW_KEY_F4 -> 0x73;
            case GLFW.GLFW_KEY_F5 -> 0x74;
            case GLFW.GLFW_KEY_F6 -> 0x75;
            case GLFW.GLFW_KEY_F7 -> 0x76;
            case GLFW.GLFW_KEY_F8 -> 0x77;
            case GLFW.GLFW_KEY_F9 -> 0x78;
            case GLFW.GLFW_KEY_F10 -> 0x79;
            case GLFW.GLFW_KEY_F11 -> 0x7A;
            case GLFW.GLFW_KEY_F12 -> 0x7B;
            case GLFW.GLFW_KEY_KP_DECIMAL -> 0x6E;
            case GLFW.GLFW_KEY_KP_DIVIDE -> 0x6F;
            case GLFW.GLFW_KEY_KP_MULTIPLY -> 0x6A;
            case GLFW.GLFW_KEY_KP_SUBTRACT -> 0x6D;
            case GLFW.GLFW_KEY_KP_ADD -> 0x6B;
            case GLFW.GLFW_KEY_MINUS -> 0xBD;
            case GLFW.GLFW_KEY_EQUAL -> 0xBB;
            case GLFW.GLFW_KEY_LEFT_BRACKET -> 0xDB;
            case GLFW.GLFW_KEY_RIGHT_BRACKET -> 0xDD;
            case GLFW.GLFW_KEY_BACKSLASH -> 0xDC;
            case GLFW.GLFW_KEY_SEMICOLON -> 0xBA;
            case GLFW.GLFW_KEY_APOSTROPHE -> 0xDE;
            case GLFW.GLFW_KEY_GRAVE_ACCENT -> 0xC0;
            case GLFW.GLFW_KEY_COMMA -> 0xBC;
            case GLFW.GLFW_KEY_PERIOD -> 0xBE;
            case GLFW.GLFW_KEY_SLASH -> 0xBF;
            case GLFW.GLFW_KEY_ESCAPE -> 0; // 不转发
            default -> glfwKey;
        };
    }

    /**
     * DOM KeyboardEvent.key 名；Esc 返回 null。
     */
    @Nullable
    public static String glfwToDomKey(int glfwKey) {
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE) {
            return null;
        }
        if (glfwKey >= GLFW.GLFW_KEY_A && glfwKey <= GLFW.GLFW_KEY_Z) {
            return String.valueOf((char) ('a' + (glfwKey - GLFW.GLFW_KEY_A)));
        }
        if (glfwKey >= GLFW.GLFW_KEY_0 && glfwKey <= GLFW.GLFW_KEY_9) {
            return String.valueOf((char) ('0' + (glfwKey - GLFW.GLFW_KEY_0)));
        }
        return switch (glfwKey) {
            case GLFW.GLFW_KEY_SPACE -> " ";
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> "Enter";
            case GLFW.GLFW_KEY_TAB -> "Tab";
            case GLFW.GLFW_KEY_BACKSPACE -> "Backspace";
            case GLFW.GLFW_KEY_DELETE -> "Delete";
            case GLFW.GLFW_KEY_INSERT -> "Insert";
            case GLFW.GLFW_KEY_HOME -> "Home";
            case GLFW.GLFW_KEY_END -> "End";
            case GLFW.GLFW_KEY_PAGE_UP -> "PageUp";
            case GLFW.GLFW_KEY_PAGE_DOWN -> "PageDown";
            case GLFW.GLFW_KEY_LEFT -> "ArrowLeft";
            case GLFW.GLFW_KEY_UP -> "ArrowUp";
            case GLFW.GLFW_KEY_RIGHT -> "ArrowRight";
            case GLFW.GLFW_KEY_DOWN -> "ArrowDown";
            case GLFW.GLFW_KEY_F5 -> "F5";
            default -> null;
        };
    }

    /** 是否应作为「特殊键」走 JS keydown/keyup 兜底（可打印字靠 charTyped）。 */
    public static boolean isSpecialForwardKey(int glfwKey) {
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE) {
            return false;
        }
        String k = glfwToDomKey(glfwKey);
        if (k == null) {
            return false;
        }
        // 单字符字母数字靠 charTyped，不必 JS 双发
        return k.length() > 1 || k.equals(" ");
    }
}
