package com.example.block;

import com.example.audio.ConcertAudioManager;
import com.example.network.RemoteConsoleListPacket;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.world.World;

import java.util.Comparator;
import java.util.List;

/**
 * 手持遥控器：右键读取当前世界控制台并弹出选择界面。
 */
public class RemoteControllerItem extends Item {
    public RemoteControllerItem(Settings settings) {
        super(settings);
    }

    @Override
    public ActionResult use(World world, PlayerEntity user, Hand hand) {
        if (!world.isClient() && user instanceof ServerPlayerEntity serverPlayer) {
            List<RemoteConsoleListPacket.ConsoleEntry> entries = ConcertAudioManager.getLoadedConsoles(world).stream()
                    .filter(console -> !console.isRemoved())
                    .sorted(Comparator
                            .comparing(MusicConsoleBlockEntity::getConsoleDisplayName)
                            .thenComparing(console -> console.getPos().asLong()))
                    .map(console -> new RemoteConsoleListPacket.ConsoleEntry(
                            console.getPos(),
                            console.getConsoleDisplayName()))
                    .toList();

            RemoteConsoleListPacket.sendToPlayer(serverPlayer, entries);
            if (entries.isEmpty()) {
                serverPlayer.sendMessage(Text.literal("当前世界未找到可用控制台"), true);
            }
        }

        return ActionResult.SUCCESS;
    }
}
