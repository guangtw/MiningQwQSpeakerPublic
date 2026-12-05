package com.example.client;

import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

/** 本机正在远程操控舞台网页时，向服务端上报播放时钟。 */
public final class StagePlaybackDirector {
    private static volatile BlockPos consolePos;

    private StagePlaybackDirector() {
    }

    public static void arm(@Nullable BlockPos pos) {
        consolePos = pos;
    }

    @Nullable
    public static BlockPos consolePos() {
        return consolePos;
    }
}
