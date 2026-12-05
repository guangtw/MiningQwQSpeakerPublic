package com.example.audio.soundfield.propagation;

import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.sound.BlockSoundGroup;

import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.BAMBOO;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.DENSE_CRYSTAL;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.ELASTIC;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.GLASS_ICE;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.GRANULAR;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.HARD_STONE;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.MASONRY;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.METAL;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.POROUS_STONE;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.SNOW_SPONGE;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.VEGETATION;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.VOLCANIC_ROCK;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.WOOD;
import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.WOOL;

/**
 * 方块 → 声学属性（吸收 / 粗糙度 / 高频保持）。
 * 数值独立构建，不依赖外部模组源码文件。
 */
public final class MaterialTable {

    private static final AcousticMaterial CRYSTAL = material(
            DENSE_CRYSTAL, 0.02f, 0.06f, 0.99f, 1.40f, 0.80f, 1.72f, 0.80f);
    private static final AcousticMaterial VOLCANIC = material(
            VOLCANIC_ROCK, 0.035f, 0.16f, 0.92f, 1.35f, 0.74f, 1.55f, 0.82f);
    private static final AcousticMaterial METALLIC = material(
            METAL, 0.035f, 0.13f, 0.95f, 1.25f, 0.70f, 1.58f, 0.78f);
    private static final AcousticMaterial GLASSY = material(
            GLASS_ICE, 0.05f, 0.06f, 0.94f, 0.60f, 0.45f, 1.02f, 0.35f);
    private static final AcousticMaterial STONE = material(
            HARD_STONE, 0.07f, 0.28f, 0.82f, 0.90f, 0.50f, 1.15f, 0.65f);
    private static final AcousticMaterial BRICK = material(
            MASONRY, 0.12f, 0.45f, 0.70f, 0.88f, 0.48f, 1.10f, 0.78f);
    private static final AcousticMaterial POROUS = material(
            POROUS_STONE, 0.24f, 0.64f, 0.44f, 0.70f, 0.42f, 0.98f, 1.02f);
    private static final AcousticMaterial TIMBER = material(
            WOOD, 0.24f, 0.50f, 0.48f, 0.50f, 0.35f, 0.70f, 0.90f);
    private static final AcousticMaterial BAMBOO_MAT = material(
            BAMBOO, 0.30f, 0.58f, 0.38f, 0.35f, 0.28f, 0.62f, 0.98f);
    private static final AcousticMaterial FIBER = material(
            WOOL, 0.78f, 0.90f, 0.14f, 0.15f, 0.15f, 1.25f, 1.60f);
    private static final AcousticMaterial EARTH = material(
            GRANULAR, 0.60f, 0.84f, 0.18f, 0.45f, 0.26f, 0.88f, 1.35f);
    private static final AcousticMaterial PLANTS = material(
            VEGETATION, 0.60f, 0.91f, 0.11f, 0.18f, 0.18f, 0.95f, 1.48f);
    private static final AcousticMaterial SOFT_POROUS = material(
            SNOW_SPONGE, 0.86f, 0.88f, 0.07f, 0.12f, 0.12f, 1.32f, 1.72f);
    private static final AcousticMaterial RUBBERY = material(
            ELASTIC, 0.46f, 0.11f, 0.20f, 0.38f, 0.30f, 0.96f, 1.36f);

    private MaterialTable() {
    }

    public static AcousticMaterial of(BlockState state) {
        return profileOf(state);
    }

    public static AcousticMaterial profileOf(BlockState state) {
        if (state == null || state.isAir()) return AcousticMaterial.NEUTRAL;
        String blockPath = "";
        String soundPath = "";
        try {
            blockPath = Registries.BLOCK.getId(state.getBlock()).getPath();
        } catch (Throwable ignored) {
        }
        try {
            soundPath = StepSoundPath.of(state.getSoundGroup().getStepSound());
        } catch (Throwable ignored) {
        }
        AcousticMaterial named = ofNames(blockPath, soundPath);
        if (named.family() != AcousticMaterial.Family.NEUTRAL) return named;
        try {
            if (state.isIn(BlockTags.WOOL) || state.isIn(BlockTags.WOOL_CARPETS)) return FIBER;
            if (state.isIn(BlockTags.PLANKS) || state.isIn(BlockTags.LOGS)) return TIMBER;
            if (state.isIn(BlockTags.LEAVES)) return PLANTS;
            if (state.isIn(BlockTags.SAND) || state.isIn(BlockTags.DIRT)) return EARTH;
            if (state.isIn(BlockTags.ICE)) return GLASSY;
            if (state.isIn(BlockTags.TERRACOTTA)) return BRICK;
            if (state.isIn(BlockTags.BASE_STONE_OVERWORLD)
                    || state.isIn(BlockTags.BASE_STONE_NETHER)) return STONE;
        } catch (Throwable ignored) {
        }
        return AcousticMaterial.NEUTRAL;
    }

    public static AcousticMaterial ofSoundGroup(BlockSoundGroup g) {
        return profileOfSoundGroup(g);
    }

    public static AcousticMaterial profileOfSoundGroup(BlockSoundGroup g) {
        String name = "";
        if (g != null) try {
            name = StepSoundPath.of(g.getStepSound()).toLowerCase();
        } catch (Exception ignored) {
        }
        return ofNames("", name);
    }

    public static AcousticMaterial ofNames(String blockPath, String soundPath) {
        String block = blockPath != null ? blockPath.toLowerCase() : "";
        String sound = soundPath != null ? soundPath.toLowerCase() : "";
        String name = block + " " + sound;

        // 矿石以宿主岩石为主；整块宝石才使用致密晶体。
        if (contains(block, "diamond_ore", "emerald_ore")) return STONE;
        if (contains(block, "diamond_block", "emerald_block", "amethyst_block", "budding_amethyst")) {
            return CRYSTAL;
        }
        if (contains(block, "obsidian")) return VOLCANIC;
        if (block.equals("shelf_mushroom") || block.equals("red_shrub")
                || block.endsWith("poplar_leaves") || block.endsWith("poplar_sapling")) return PLANTS;
        if (block.startsWith("poplar_") || block.startsWith("stripped_poplar_")) return TIMBER;
        // 多孔岩必须先于 loose sand / generic stone。
        if (contains(block, "sandstone", "tuff", "calcite", "dripstone")) return POROUS;
        if (contains(block, "concrete", "terracotta", "brick", "quartz", "prismarine", "tile")) {
            return BRICK;
        }
        if (contains(name, "wool", "carpet", "acoustic_fiber")) return FIBER;
        if (contains(name, "snow", "powder_snow", "sponge")) return SOFT_POROUS;
        if (contains(name, "glass", "ice")) return GLASSY;
        if (contains(name, "metal", "anvil", "copper", "netherite", "iron", "chain",
                "steel", "bronze", "gold_block")) return METALLIC;
        if (contains(name, "bamboo")) return BAMBOO_MAT;
        if (contains(name, "wood", "plank", "log", "stem", "hyphae", "ladder", "cherry",
                "hanging_sign", "bookshelf", "barrel", "chest", "acoustic_panel")) return TIMBER;
        if (contains(name, "gravel", "sand", "soul", "dirt", "mud", "clay", "rooted")) return EARTH;
        if (contains(name, "grass", "crop", "vine", "azalea", "leaf", "leaves", "fungus",
                "root", "nylium", "moss", "sculk", "hay")) return PLANTS;
        if (contains(name, "stone", "deepslate", "basalt", "blackstone", "marble", "granite",
                "diorite", "andesite", "ore")) return STONE;
        if (contains(name, "slime", "honey", "rubber")) return RUBBERY;
        return AcousticMaterial.NEUTRAL;
    }

    private static AcousticMaterial material(
            AcousticMaterial.Family family,
            float absorption,
            float roughness,
            float hfReflect,
            float mass,
            float lowLoss,
            float midLoss,
            float highLoss) {
        return new AcousticMaterial(
                family, absorption, roughness, hfReflect, mass, lowLoss, midLoss, highLoss);
    }

    private static boolean contains(String name, String... keys) {
        for (String k : keys) {
            if (name.contains(k)) {
                return true;
            }
        }
        return false;
    }
}
