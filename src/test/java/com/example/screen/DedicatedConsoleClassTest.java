package com.example.screen;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

public class DedicatedConsoleClassTest {
    @Test
    public void sharedMenuBytecodeHasNoMinecraftClientReferences() throws Exception {
        // The test classpath uses Yarn names. Inspect the compiled menu without starting a client.
        try (InputStream menu = getClass().getResourceAsStream("MusicConsoleScreenHandler.class")) {
            assertNotNull("Missing compiled console menu", menu);
            String bytecode = new String(menu.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse("A dedicated server cannot load Minecraft client classes from the shared menu",
                    bytecode.contains("net/minecraft/client/"));
        }
    }
}
