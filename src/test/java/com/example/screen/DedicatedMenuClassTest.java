package com.example.screen;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class DedicatedMenuClassTest {
    @Test
    public void registeredMenusLinkOnDedicatedServers() throws Exception {
        for (String type : new String[]{"ModScreens", "MusicConsoleScreenHandler", "SpeakerScreenHandler"}) {
            try (var stream = getClass().getResourceAsStream(type + ".class")) {
                assertNotNull(type, stream);
                var bytecode = new String(stream.readAllBytes(), StandardCharsets.ISO_8859_1);
                assertFalse(type + " references a client-only Minecraft class", bytecode.contains("net/minecraft/client/"));
            }
        }
    }
}
