package com.example.client;

import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端记住每个音乐控制台上次打开的 UI 分页（仅本机会话内有效，重启游戏后仍保留至进程退出）。
 */
public final class ConsoleUiMemory {
    private static final Map<Long, String> LAST_PAGE_BY_POS = new ConcurrentHashMap<>();

    private ConsoleUiMemory() {
    }

    public static void savePage(@Nullable BlockPos consolePos, @Nullable String pageName) {
        if (consolePos == null || pageName == null || pageName.isBlank()) {
            return;
        }
        LAST_PAGE_BY_POS.put(key(consolePos), pageName.trim().toUpperCase(Locale.ROOT));
    }

    private static long key(BlockPos pos) {
        // 紧凑 key：同世界本机单人足够；多维可再扩
        return BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ());
    }
}
