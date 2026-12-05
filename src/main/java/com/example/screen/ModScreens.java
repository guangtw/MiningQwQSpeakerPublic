package com.example.screen;

import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.screen.ScreenHandlerType;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public class ModScreens {
        public static ScreenHandlerType<MusicConsoleScreenHandler> MUSIC_CONSOLE_SCREEN_HANDLER;
        public static ScreenHandlerType<MusicConsoleScreenHandler> REMOTE_CONSOLE_SCREEN_HANDLER;
        public static ScreenHandlerType<SpeakerScreenHandler> SPEAKER_SCREEN_HANDLER;

        public static void register() {
                MUSIC_CONSOLE_SCREEN_HANDLER = Registry.register(
                                Registries.SCREEN_HANDLER,
                                Identifier.of("miningqwq", "music_console"),
                                new ExtendedScreenHandlerType<>(
                                                (syncId, inventory, pos) -> new MusicConsoleScreenHandler(syncId,
                                                                inventory, pos),
                                                BlockPos.PACKET_CODEC));

                REMOTE_CONSOLE_SCREEN_HANDLER = Registry.register(
                                Registries.SCREEN_HANDLER,
                                Identifier.of("miningqwq", "remote_console"),
                                new ExtendedScreenHandlerType<>(
                                                (syncId, inventory, pos) -> new MusicConsoleScreenHandler(syncId,
                                                                inventory, pos, true),
                                                BlockPos.PACKET_CODEC));

                // 统一的音箱ScreenHandler（所有音箱类型共享）
                SPEAKER_SCREEN_HANDLER = Registry.register(
                                Registries.SCREEN_HANDLER,
                                Identifier.of("miningqwq", "speaker"),
                                new ExtendedScreenHandlerType<>(
                                                (syncId, inventory, pos) -> new SpeakerScreenHandler(syncId, inventory,
                                                                pos),
                                                BlockPos.PACKET_CODEC));
        }
}