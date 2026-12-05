package com.example.util;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 世界级存盘单飞锁：同一时刻只允许一轮 {@code save}/{@code saveAll} 写盘。
 * <p>
 * 可重入：{@code saveAll} 内部会调 {@code save}，同线程嵌套不死锁。
 * 不同线程第二次 save 会阻塞到第一轮完全结束（含 flush IO）。
 * <p>
 * 属于防炸档流水线第 6 项（见 {@code docs/save-corruption-lessons.md}）。
 * 不能替代「强制 flush」或「禁 markDirty」；只保证世界级 save 串行。
 */
public final class WorldSaveMutex {
    private static final ReentrantLock LOCK = new ReentrantLock();

    private WorldSaveMutex() {
    }

    public static void runExclusive(String reason, Runnable body) {
        LOCK.lock();
        try {
            body.run();
        } finally {
            LOCK.unlock();
        }
    }

    public static <T> T callExclusive(String reason, Supplier<T> body) {
        LOCK.lock();
        try {
            return body.get();
        } finally {
            LOCK.unlock();
        }
    }

    /** 当前是否正由本线程（或任意线程）持有存盘锁。 */
    public static boolean isHeld() {
        return LOCK.isLocked();
    }

    public static boolean isHeldByCurrentThread() {
        return LOCK.isHeldByCurrentThread();
    }

    /** Test isolation only. */
    static void resetForTests() {
        while (LOCK.isHeldByCurrentThread()) {
            LOCK.unlock();
        }
    }
}
