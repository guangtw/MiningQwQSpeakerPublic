package com.example.audio.soundfield.propagation;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import org.junit.jupiter.api.Test;

import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.*;
import static org.junit.Assert.assertEquals;

public class RegisteredMaterialsTest {
    @Test public void mapsRealVanillaBlockStates() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        assertEquals(NEUTRAL, MaterialTable.of(Blocks.AIR.getDefaultState()).family());
        assertEquals(WOOL, MaterialTable.of(Blocks.WHITE_WOOL.getDefaultState()).family());
        assertEquals(GLASS_ICE, MaterialTable.of(Blocks.GLASS.getDefaultState()).family());
        assertEquals(WOOD, MaterialTable.of(Blocks.OAK_PLANKS.getDefaultState()).family());
        assertEquals(METAL, MaterialTable.of(Blocks.IRON_BLOCK.getDefaultState()).family());
    }
}
