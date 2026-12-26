package com.example.network;

import com.example.block.ModItems;
import com.example.block.MusicConsoleBlockEntity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 控制台操作权限辅助：近距离可控制；手持遥控器可远程控制。
 */
public final class ConsoleAccessControl {
    private static final java.util.Map<java.util.UUID, java.util.Map<String, Long>> LAST = new java.util.HashMap<>();

    public static boolean allow(PlayerEntity player, String action, int intervalMs) {
        return allow(player,action,intervalMs,false);
    }

    public static boolean allow(PlayerEntity player, String action, int intervalMs, boolean allowPair) {
        return reserve(LAST.computeIfAbsent(player.getUuid(), ignored -> new java.util.HashMap<>()),
                action,intervalMs,allowPair,System.nanoTime());
    }

    /** One optional advance against the next interval. Adjacent packets can
     * arrive together after a busy server tick. Never bank idle time. */
    static boolean reserve(java.util.Map<String, Long> times, String action, int intervalMs,
                           boolean allowPair, long now) {
        long interval = intervalMs * 1_000_000L;
        Long last = times.get(action);
        if (last!=null && now-last < (allowPair ? 0L : interval)) return false;
        times.put(action, last==null || now-last>=interval ? now : last+interval);
        return true;
    }

    public static void disconnect(PlayerEntity player) {
        LAST.remove(player.getUuid());
        com.example.stagelink.StageDirectory.disconnect(player);
        ScreenInputPacket.forget(player.getUuid());
    }

    public static void reset() {
        LAST.clear();
        ScreenInputPacket.forget(null);
        ScreenMediaDiscoveredPacket.reset();
    }

    private ConsoleAccessControl() {
    }

    public static boolean hasRemoteControllerInHand(PlayerEntity player) {
        if (player == null) {
            return false;
        }

        return player.getMainHandStack().isOf(ModItems.REMOTE_CONTROLLER)
                || player.getOffHandStack().isOf(ModItems.REMOTE_CONTROLLER);
    }

    public static boolean linked(PlayerEntity player, MusicConsoleBlockEntity console, net.minecraft.util.math.BlockPos pos) {
        if (pos==null || !player.getAbilities().allowModifyWorld ||
                player.squaredDistanceTo(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5)>64) return false;
        var device=com.example.util.LoadedWorldAccess.getBlockEntity(player.getWorld(),pos);
        if (device instanceof com.example.block.SpeakerBlockEntity speaker)
            return console.getPos().equals(speaker.getConsolePos());
        if (device instanceof com.example.block.WebScreenBlockEntity screen)
            return screen.isClusterOrigin() && console.getPos().equals(screen.stageOwner());
        return false;
    }

    public static boolean canControlConsole(PlayerEntity player, MusicConsoleBlockEntity console) {
        if (player == null || console == null) {
            return false;
        }

        return player.getAbilities().allowModifyWorld && !console.isRemoved() && player.getWorld() == console.getWorld()
                && (console.canPlayerUse(player) || hasRemoteControllerInHand(player)
                    || player.currentScreenHandler instanceof com.example.screen.MusicConsoleScreenHandler handler
                    && console.getPos().equals(handler.getConsolePos()) && linked(player,console,handler.accessDevice()));
    }
}
