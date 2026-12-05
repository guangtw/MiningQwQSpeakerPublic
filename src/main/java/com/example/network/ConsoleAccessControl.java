package com.example.network;

import com.example.block.ModItems;
import com.example.block.MusicConsoleBlockEntity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 控制台操作权限辅助：近距离可控制；手持遥控器可远程控制。
 */
public final class ConsoleAccessControl {
    private ConsoleAccessControl() {
    }

    public static boolean hasRemoteControllerInHand(PlayerEntity player) {
        if (player == null) {
            return false;
        }

        return player.getMainHandStack().isOf(ModItems.REMOTE_CONTROLLER)
                || player.getOffHandStack().isOf(ModItems.REMOTE_CONTROLLER);
    }

    public static boolean canControlConsole(PlayerEntity player, MusicConsoleBlockEntity console) {
        if (player == null || console == null) {
            return false;
        }

        return console.canPlayerUse(player) || hasRemoteControllerInHand(player);
    }
}
