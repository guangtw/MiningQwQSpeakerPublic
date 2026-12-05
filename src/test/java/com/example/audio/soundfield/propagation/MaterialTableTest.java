package com.example.audio.soundfield.propagation;

import org.junit.Test;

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
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MaterialTableTest {
    @Test
    public void wildernessBoundBlocksUseTheirMaterialWhenTheSoundGroupIsAmbiguous() {
        assertEquals(VEGETATION, MaterialTable.ofNames("shelf_mushroom", "wood").family());
        assertEquals(VEGETATION, MaterialTable.ofNames("red_shrub", "").family());
        assertEquals(VEGETATION, MaterialTable.ofNames("red_poplar_leaves", "").family());
        assertEquals(WOOD, MaterialTable.ofNames("poplar_stairs", "").family());
    }
    @Test
    public void sandstoneIsBetweenLooseSandAndHardStone() {
        AcousticMaterial sandstone = MaterialTable.ofNames("sandstone", "stone");
        AcousticMaterial sand = MaterialTable.ofNames("sand", "sand");
        AcousticMaterial stone = MaterialTable.ofNames("stone", "stone");

        assertTrue(sandstone.absorption() > stone.absorption());
        assertTrue(sandstone.absorption() < sand.absorption());
        assertTrue(sandstone.roughness() > stone.roughness());
        assertTrue(sandstone.hfReflect() < stone.hfReflect());
        assertTrue(sandstone.hfReflect() > sand.hfReflect());
    }

    @Test
    public void redSandstoneDoesNotFallThroughToLooseSand() {
        AcousticMaterial red = MaterialTable.ofNames("red_sandstone", "stone");
        AcousticMaterial loose = MaterialTable.ofNames("red_sand", "sand");

        assertTrue(red.absorption() < loose.absorption());
        assertTrue(red.hfReflect() > loose.hfReflect());
    }

    @Test
    public void classifiesRepresentativeVanillaAndModdedMaterials() {
        assertFamily(DENSE_CRYSTAL, "diamond_block", "metal");
        assertFamily(HARD_STONE, "diamond_ore", "stone");
        assertFamily(METAL, "iron_block", "metal");
        assertFamily(GLASS_ICE, "glass_pane", "glass");
        assertFamily(VOLCANIC_ROCK, "obsidian", "stone");
        assertFamily(MASONRY, "red_concrete", "stone");
        assertFamily(POROUS_STONE, "sandstone", "stone");
        assertFamily(WOOD, "oak_planks", "wood");
        assertFamily(BAMBOO, "bamboo_mosaic", "bamboo_wood");
        assertFamily(WOOL, "white_wool", "wool");
        assertFamily(GRANULAR, "packed_mud", "mud");
        assertFamily(VEGETATION, "oak_leaves", "grass");
        assertFamily(SNOW_SPONGE, "wet_sponge", "sponge");
        assertFamily(ELASTIC, "slime_block", "slime");
        assertFamily(METAL, "modid:steel_block", "modid:steel");
        assertFamily(HARD_STONE, "modid:polished_marble", "modid:stone");
        assertFamily(WOOD, "modid:oak_acoustic_panel", "modid:wood");
    }

    @Test
    public void keyFamiliesPreservePhysicalOrdering() {
        AcousticMaterial diamond = MaterialTable.ofNames("diamond_block", "metal");
        AcousticMaterial stone = MaterialTable.ofNames("stone", "stone");
        AcousticMaterial wood = MaterialTable.ofNames("oak_planks", "wood");
        AcousticMaterial wool = MaterialTable.ofNames("white_wool", "wool");

        assertTrue(diamond.hfReflect() > stone.hfReflect());
        assertTrue(stone.mass() > wood.mass());
        assertTrue(wool.absorption() > wood.absorption());
        assertTrue(wool.lowLoss() < wool.midLoss());
    }

    private static void assertFamily(
            AcousticMaterial.Family family, String blockPath, String soundPath) {
        assertEquals(family, MaterialTable.ofNames(blockPath, soundPath).family());
    }
}
