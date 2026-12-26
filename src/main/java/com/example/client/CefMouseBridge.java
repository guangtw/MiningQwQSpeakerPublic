package com.example.client;

import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import org.cef.event.CefMouseEvent;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 绕过 MCEF {@code sendMousePress/Release} 的按键编号陷阱。
 * <p>
 * 本 mod 依赖的 CinemaMod/java-cef 分叉中，原生层 {@code N_SendMouseEvent}
 * 按 <strong>GLFW</strong> 编号解释 {@code getButton()}：
 * {@code 0=左(MBT_LEFT), 1=中(MBT_MIDDLE), 2=右(MBT_RIGHT)}，
 * 其它值一律丢弃事件（既不派发也不进入 btnMask 以外的任何通道）。
 * MCEF 官方路径（{@code sendMousePress}）内部会把 MC 编号 1↔2 对调成 GLFW 编号。
 * <p>
 * 因此这里直接构造正确的 CefMouseEvent：type 用 GLFW_PRESS(1)/GLFW_RELEASE(0)，
 * button 用 MC→GLFW 对调后的编号，modifiers 携带 AWT 按钮掩码（0x10/0x20/0x40，
 * 原生层原样翻译为 EVENTFLAG_*_MOUSE_BUTTON）。
 * <p>
 * 历史教训：曾按上游 JCEF 的 AWT 编号（1=左,2=中,3=右）发送，导致
 * 左键→中键（页面自动滚动）、右键→丢弃（完全失灵）、中键→右键。
 */
public final class CefMouseBridge {

    /** 与 MCEF / AWT 一致 */
    public static final int BUTTON1_MASK = 16; // 左
    public static final int BUTTON2_MASK = 32; // 中
    public static final int BUTTON3_MASK = 64; // 右

    /**
     * MCEF 源码里 press/release 用的是 GLFW_PRESS=1 / GLFW_RELEASE=0
     * （move 仍用 AWT MOUSE_MOVED=503）。
     */
    private static final int EV_PRESS = 1;
    private static final int EV_RELEASE = 0;

    private static Field btnMaskField;
    private static Method sendMouseEventMethod;
    private static boolean reflectReady;
    private static boolean reflectFailed;

    private CefMouseBridge() {
    }

    /**
     * @param glfwButton MC/GLFW：0=左, 1=右, 2=中
     */
    public static void press(RinkuBrowser browser, int x, int y, int glfwButton) {
        if (browser == null) {
            return;
        }
        if (sendDirect(browser, x, y, glfwButton, true)) {
            return;
        }
        // 反射失败时退回 MCEF（左键仍可能无效，至少不崩）
        try {
            browser.sendMousePress(x, y, glfwButton);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[CefMouse] press fallback: {}", t.getClass().getSimpleName());
        }
    }

    /**
     * @param glfwButton MC/GLFW：0=左, 1=右, 2=中
     */
    public static void release(RinkuBrowser browser, int x, int y, int glfwButton) {
        if (browser == null) {
            return;
        }
        if (sendDirect(browser, x, y, glfwButton, false)) {
            return;
        }
        try {
            browser.sendMouseRelease(x, y, glfwButton);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[CefMouse] release fallback: {}", t.getClass().getSimpleName());
        }
    }

    /** 清空 MCEF 内部 btnMask，避免上次未 release 导致后续点击失灵 */
    public static void clearButtonMask(@Nullable RinkuBrowser browser) {
        if (browser == null || !ensureReflect()) {
            return;
        }
        try {
            btnMaskField.setInt(browser, 0);
        } catch (Throwable ignored) {
        }
    }

    private static boolean sendDirect(RinkuBrowser browser, int x, int y, int glfwButton, boolean press) {
        if (!ensureReflect()) {
            return false;
        }
        try {
            int nativeButton = toNativeGlfwButton(glfwButton);
            int bit = toMaskBit(glfwButton);
            int mask = btnMaskField.getInt(browser);
            if (press) {
                mask |= bit;
            } else if ((mask & bit) != 0) {
                mask ^= bit;
            }
            btnMaskField.setInt(browser, mask);

            CefMouseEvent event = new CefMouseEvent(
                    press ? EV_PRESS : EV_RELEASE,
                    x, y,
                    1,
                    nativeButton,
                    mask);
            sendMouseEventMethod.invoke(browser, event);
            return true;
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[CefMouse] sendDirect failed: {}", t.getClass().getSimpleName());
            return false;
        }
    }

    /** MC/GLFW → 原生期望的 GLFW 编号（0=左, 1=中, 2=右）。与 MCEF 内部 1↔2 对调一致。 */
    private static int toNativeGlfwButton(int glfwButton) {
        return switch (glfwButton) {
            case 1 -> 2; // 右
            case 2 -> 1; // 中
            default -> 0; // 左
        };
    }

    private static int toMaskBit(int glfwButton) {
        return switch (glfwButton) {
            case 1 -> BUTTON3_MASK; // 右
            case 2 -> BUTTON2_MASK; // 中
            default -> BUTTON1_MASK; // 左
        };
    }

    private static boolean ensureReflect() {
        if (reflectReady) {
            return true;
        }
        if (reflectFailed) {
            return false;
        }
        try {
            btnMaskField = RinkuBrowser.class.getDeclaredField("btnMask");
            btnMaskField.setAccessible(true);
            sendMouseEventMethod = null;
            Class<?> c = RinkuBrowser.class;
            while (c != null && sendMouseEventMethod == null) {
                try {
                    sendMouseEventMethod = c.getDeclaredMethod("sendMouseEvent", CefMouseEvent.class);
                } catch (NoSuchMethodException e) {
                    c = c.getSuperclass();
                }
            }
            if (sendMouseEventMethod == null) {
                throw new NoSuchMethodException("sendMouseEvent(CefMouseEvent)");
            }
            sendMouseEventMethod.setAccessible(true);
            reflectReady = true;
            return true;
        } catch (Throwable t) {
            reflectFailed = true;
            MiningQwQMod.LOGGER.warn("[CefMouse] reflect init failed, mouse may only work with middle button: {}",
                    t.getClass().getSimpleName());
            return false;
        }
    }
}
