package com.example.util;

import java.util.function.Supplier;

/**
 * try/finally wrapper around a world-save critical section so
 * {@link SaveSafety} depth always exits even if save throws.
 * Shared by production save paths and unit tests.
 * <p>
 * 生产路径由 {@code MinecraftServerSaveMixin} 直接 enter/exit；本类供单测与
 * 其它需要与 SaveSafety 对齐的模拟存盘。经验文档：{@code docs/save-corruption-lessons.md}。
 */
public final class WorldSaveGuard {
    private WorldSaveGuard() {
    }

    public static void run(String reason, Runnable body) {
        SaveSafety.enterWorldSave(reason);
        try {
            body.run();
        } finally {
            SaveSafety.exitWorldSave(reason);
        }
    }

    public static <T> T call(String reason, Supplier<T> body) {
        SaveSafety.enterWorldSave(reason);
        try {
            return body.get();
        } finally {
            SaveSafety.exitWorldSave(reason);
        }
    }
}
