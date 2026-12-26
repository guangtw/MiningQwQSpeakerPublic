package com.example.block;

import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.text.Text;
import net.minecraft.item.ItemGroup;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;

import java.util.List;

public class ModItems {
        private static Item.Settings hardware(String name) {
                return new Item.Settings().registryKey(keyOf(name)).maxCount(1);
        }

        public static final Item MICROPHONE = new Item(hardware("stage_microphone"));
        public static final Item MIC_STAND = new BlockItem(ModBlocks.MIC_STAND,hardware("mic_stand"));
        public static final Item MIC_RECEIVER = new BlockItem(ModBlocks.MIC_RECEIVER,hardware("mic_receiver"));
        public static final Item MIC_MIXER = new BlockItem(ModBlocks.MIC_MIXER,hardware("mic_mixer"));

        private static RegistryKey<Item> keyOf(String name) {
                return RegistryKey.of(Registries.ITEM.getKey(), Identifier.of("miningqwq", name));
        }

        public static final RegistryKey<ItemGroup> SPEAKER_TAB_KEY = RegistryKey.of(
                        Registries.ITEM_GROUP.getKey(), Identifier.of("miningqwq", "speakers"));

        public static final Item SURROUND_SPEAKER_ITEM = new BlockItem(ModBlocks.SURROUND_SPEAKER_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("surround_speaker"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7环绕音响 - 演唱会空间覆盖")))));

        public static final Item LINE_ARRAY_SPEAKER_ITEM = new BlockItem(ModBlocks.LINE_ARRAY_SPEAKER_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("line_array_speaker"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7线阵音响 - 支持折弯吊挂")))));

        public static final Item STAGE_LAMP_ITEM = new BlockItem(ModBlocks.STAGE_LAMP_BLOCK,
                        new Item.Settings().registryKey(keyOf("stage_lamp"))
                                        .component(DataComponentTypes.LORE, new LoreComponent(List.of(
                                                        Text.translatable("tooltip.miningqwq.stage_lamp")))));

        public static final Item SCAFFOLD_ITEM = new BlockItem(ModBlocks.SCAFFOLD_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("scaffold"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7演唱会脚手架 - 自动连接与定向")))));

        public static final Item SUBWOOFER_ITEM = new BlockItem(ModBlocks.SUBWOOFER_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("subwoofer"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7低音炮 - 震撼重低音")))));

        public static final Item TWEETER_ITEM = new BlockItem(ModBlocks.TWEETER_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("tweeter"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7高音单元 - 清晰高音")))));

        public static final Item MUSIC_CONSOLE_ITEM = new BlockItem(ModBlocks.MUSIC_CONSOLE_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("music_console"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7音乐控制台 - 控制所有音响设备")))));

        public static final Item WEB_SCREEN_ITEM = new BlockItem(ModBlocks.WEB_SCREEN_BLOCK,
                        new Item.Settings()
                                        .registryKey(keyOf("web_screen"))
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7网页屏幕 - 在方块上显示网页内容")))));

        public static final Item REMOTE_CONTROLLER = new RemoteControllerItem(
                        new Item.Settings()
                                        .registryKey(keyOf("remote_controller"))
                                        .maxCount(1)
                                        .component(DataComponentTypes.LORE,
                                                        new LoreComponent(List.of(
                                                                        Text.literal("§7遥控器 - 远程控制控制台")))));

        public static final ItemGroup SPEAKER_TAB = FabricItemGroup.builder()
                        .icon(() -> new ItemStack(ModBlocks.SURROUND_SPEAKER_BLOCK))
                        .displayName(Text.translatable("itemGroup.miningqwq.speakers"))
                        .entries((displayContext, entries) -> {
                                entries.add(ModBlocks.SURROUND_SPEAKER_BLOCK);
                                entries.add(ModBlocks.LINE_ARRAY_SPEAKER_BLOCK);
                                entries.add(ModBlocks.SCAFFOLD_BLOCK);
                                entries.add(ModBlocks.STAGE_LAMP_BLOCK);
                                entries.add(ModBlocks.SUBWOOFER_BLOCK);
                                entries.add(ModBlocks.TWEETER_BLOCK);
                                entries.add(ModBlocks.MUSIC_CONSOLE_BLOCK);
                                entries.add(ModBlocks.WEB_SCREEN_BLOCK);
                                entries.add(REMOTE_CONTROLLER);
                                entries.add(MICROPHONE);
                                entries.add(MIC_STAND);
                                entries.add(MIC_RECEIVER);
                                entries.add(MIC_MIXER);
                        })
                        .build();

        public static void register() {
                Registry.register(Registries.ITEM_GROUP, SPEAKER_TAB_KEY, SPEAKER_TAB);
                Registry.register(Registries.ITEM,Identifier.of("miningqwq","stage_microphone"),MICROPHONE);
                Registry.register(Registries.ITEM,Identifier.of("miningqwq","mic_stand"),MIC_STAND);
                Registry.register(Registries.ITEM,Identifier.of("miningqwq","mic_receiver"),MIC_RECEIVER);
                Registry.register(Registries.ITEM,Identifier.of("miningqwq","mic_mixer"),MIC_MIXER);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "surround_speaker"),
                                SURROUND_SPEAKER_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "line_array_speaker"),
                                LINE_ARRAY_SPEAKER_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "stage_lamp"),
                                STAGE_LAMP_ITEM);
                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "scaffold"),
                                SCAFFOLD_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "subwoofer"),
                                SUBWOOFER_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "tweeter"),
                                TWEETER_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "music_console"),
                                MUSIC_CONSOLE_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "web_screen"),
                                WEB_SCREEN_ITEM);

                Registry.register(Registries.ITEM, Identifier.of("miningqwq", "remote_controller"),
                                REMOTE_CONTROLLER);

        }
}
