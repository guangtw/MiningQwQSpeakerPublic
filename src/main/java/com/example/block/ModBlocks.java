package com.example.block;

import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.block.Block;
import net.minecraft.block.entity.BlockEntityType;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import java.util.function.Function;

public class ModBlocks {
        private static RegistryKey<Block> keyOf(String name) {
                return RegistryKey.of(Registries.BLOCK.getKey(), Identifier.of("miningqwq", name));
        }

        private static Block register(String name, Function<Block.Settings, Block> blockFactory,
                        Block.Settings settings) {
                RegistryKey<Block> blockKey = keyOf(name);
                Block block = blockFactory.apply(settings.registryKey(blockKey));
                return Registry.register(Registries.BLOCK, blockKey, block);
        }

        public static final Block MIC_STAND = hardware("mic_stand",0);
        public static final Block MIC_RECEIVER = hardware("mic_receiver",1);
        public static final Block MIC_MIXER = hardware("mic_mixer",2);

        private static Block hardware(String id,int kind) {
                return register(id,s -> new MicUnit(s,kind),Block.Settings.create().strength(.8f).nonOpaque());
        }

        // 所有音箱方块都使用统一的SpeakerBlockEntity
        public static final Block SURROUND_SPEAKER_BLOCK = register(
                        "surround_speaker",
                        SurroundSpeakerBlock::new,
                        Block.Settings.create()
                                        .strength(0.6f)
                                        .nonOpaque());

        public static final Block LINE_ARRAY_SPEAKER_BLOCK = register(
                        "line_array_speaker",
                        LineArraySpeakerBlock::new,
                        Block.Settings.create()
                                        .strength(0.6f)
                                        .nonOpaque());

        public static final Block STAGE_LAMP_BLOCK = register(
                        "stage_lamp",
                        StageLampBlock::new,
                        Block.Settings.create().strength(0.8f).nonOpaque()
                                        .luminance(state -> state.get(StageLampBlock.LIT) ? state.get(StageLampBlock.LEVEL) : 0));

        public static final Block SCAFFOLD_BLOCK = register(
                        "scaffold",
                        ScaffoldBlock::new,
                        Block.Settings.create()
                                        .strength(1.5f)
                                        .nonOpaque());

        public static final Block SUBWOOFER_BLOCK = register(
                        "subwoofer",
                        SubwooferBlock::new,
                        Block.Settings.create()
                                        .strength(1.0f)
                                        .nonOpaque());

        public static final Block TWEETER_BLOCK = register(
                        "tweeter",
                        TweeterBlock::new,
                        Block.Settings.create()
                                        .strength(0.4f)
                                        .nonOpaque());

        public static final Block MUSIC_CONSOLE_BLOCK = register(
                        "music_console",
                        MusicConsoleBlock::new,
                        Block.Settings.create()
                                        .strength(0.8f)
                                        .nonOpaque());

        public static final Block WEB_SCREEN_BLOCK = register(
                        "web_screen",
                        WebScreenBlock::new,
                        Block.Settings.create()
                                        .strength(1.2f)
                                        .nonOpaque());

        // 统一的音箱BlockEntity类型
        public static BlockEntityType<SpeakerBlockEntity> SPEAKER_BLOCK_ENTITY;
        public static BlockEntityType<MusicConsoleBlockEntity> MUSIC_CONSOLE_BLOCK_ENTITY;
        public static BlockEntityType<WebScreenBlockEntity> WEB_SCREEN_BLOCK_ENTITY;

        public static BlockEntityType<MicUnitEntity> MIC_UNIT_ENTITY;
        public static BlockEntityType<StageLampEntity> STAGE_LAMP_ENTITY;

        public static void register() {
                MIC_UNIT_ENTITY = Registry.register(Registries.BLOCK_ENTITY_TYPE,
                                Identifier.of("miningqwq", "mic_unit"),
                                FabricBlockEntityTypeBuilder.create(MicUnitEntity::new,
                                                MIC_STAND, MIC_RECEIVER, MIC_MIXER).build());
                STAGE_LAMP_ENTITY = Registry.register(
                                Registries.BLOCK_ENTITY_TYPE, Identifier.of("miningqwq", "stage_lamp"),
                                FabricBlockEntityTypeBuilder.create(StageLampEntity::new, STAGE_LAMP_BLOCK).build());

                // 注册统一的音箱BlockEntity（所有音箱方块共享）
                SPEAKER_BLOCK_ENTITY = Registry.register(
                                Registries.BLOCK_ENTITY_TYPE,
                                Identifier.of("miningqwq", "speaker"),
                                FabricBlockEntityTypeBuilder.create(
                                                (pos, state) -> new SpeakerBlockEntity(ModBlocks.SPEAKER_BLOCK_ENTITY,
                                                                pos, state),
                                                SURROUND_SPEAKER_BLOCK,
                                                LINE_ARRAY_SPEAKER_BLOCK,
                                                SUBWOOFER_BLOCK,
                                                TWEETER_BLOCK).build());

                // 注册控制台BlockEntity
                MUSIC_CONSOLE_BLOCK_ENTITY = Registry.register(
                                Registries.BLOCK_ENTITY_TYPE,
                                Identifier.of("miningqwq", "music_console"),
                                FabricBlockEntityTypeBuilder.create(
                                                MusicConsoleBlockEntity::new,
                                                MUSIC_CONSOLE_BLOCK).build());

                WEB_SCREEN_BLOCK_ENTITY = Registry.register(
                                Registries.BLOCK_ENTITY_TYPE,
                                Identifier.of("miningqwq", "web_screen"),
                                FabricBlockEntityTypeBuilder.create(
                                                WebScreenBlockEntity::new,
                                                WEB_SCREEN_BLOCK).build());
        }
}