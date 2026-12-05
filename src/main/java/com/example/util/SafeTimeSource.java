package com.example.util;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * JVM-safe time source used when the vanilla measuring clock may call into
 * {@code GLFW.glfwGetTime()} after the client has torn down GLFW.
 * <p>
 * Historical crash (2026-08-07): integrated server tick / {@code Saving worlds}
 * NPE at {@code glfwGetTime} → incomplete region write → empty world.
 * Wired by {@code UtilTimeSafetyMixin}; self-check via {@link #wasWrapperTouched()}
 * on {@code SERVER_STARTED}. Full notes: {@code docs/save-corruption-lessons.md}.
 * <p>
 * Pure Java — unit-testable without Minecraft or LWJGL.
 */
public final class SafeTimeSource {
    private static final AtomicBoolean FALLBACK_USED = new AtomicBoolean(false);
    private static final AtomicBoolean WRAPPER_TOUCHED = new AtomicBoolean(false);

    private SafeTimeSource() {
    }

    /**
     * Call the original measuring clock; on any failure return {@link System#nanoTime()}.
     */
    public static long measureNano(LongSupplier original) {
        WRAPPER_TOUCHED.set(true);
        if (original == null) {
            FALLBACK_USED.set(true);
            return System.nanoTime();
        }
        try {
            return original.getAsLong();
        } catch (Throwable t) {
            FALLBACK_USED.set(true);
            return System.nanoTime();
        }
    }

    /**
     * Call the original measuring clock in ms; on any failure return JVM wall ms from nanoTime.
     */
    public static long measureMs(LongSupplier original) {
        WRAPPER_TOUCHED.set(true);
        if (original == null) {
            FALLBACK_USED.set(true);
            return System.nanoTime() / 1_000_000L;
        }
        try {
            return original.getAsLong();
        } catch (Throwable t) {
            FALLBACK_USED.set(true);
            return System.nanoTime() / 1_000_000L;
        }
    }

    /** True after any call through {@link #measureNano} / {@link #measureMs} (mixin self-check). */
    public static boolean wasWrapperTouched() {
        return WRAPPER_TOUCHED.get();
    }

    /** True if at least one call had to fall back because the original clock failed. */
    public static boolean wasFallbackUsed() {
        return FALLBACK_USED.get();
    }

    /** Test isolation only. */
    static void resetForTests() {
        FALLBACK_USED.set(false);
        WRAPPER_TOUCHED.set(false);
    }
}
