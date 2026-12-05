package com.example.util;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ServerPeerDisconnectSafetyInvariantTest {

    @Test
    public void remotePlayerDisconnectCannotPermanentlySuppressIntegratedServerGameplay() throws Exception {
        String commonInitializer = Files.readString(Path.of(
                "src/main/java/com/example/MiningQwQMod.java"), StandardCharsets.UTF_8);
        String clientInitializer = Files.readString(Path.of(
                "src/main/java/com/example/client/ClientModInitializer.java"), StandardCharsets.UTF_8);

        int disconnectStart = commonInitializer.indexOf("ServerPlayConnectionEvents.DISCONNECT.register");
        assertTrue("server disconnect callback must remain registered for bounded disconnect bookkeeping",
                disconnectStart >= 0);
        int disconnectEnd = commonInitializer.indexOf("        });", disconnectStart);
        assertTrue("server disconnect callback must have a bounded body", disconnectEnd > disconnectStart);
        String disconnectBody = commonInitializer.substring(disconnectStart, disconnectEnd);

        assertFalse("a LAN peer disconnect is not an integrated-server shutdown boundary",
                disconnectBody.contains("SaveSafety.suppressDirtyWrites(true)"));
        assertTrue("actual server shutdown must still suppress dirty writes",
                commonInitializer.contains("ServerLifecycleEvents.SERVER_STOPPING.register")
                        && commonInitializer.contains("SaveSafety.suppressDirtyWrites(true)"));
        assertTrue("the local client disconnect path must retain its early quit guard",
                clientInitializer.contains("ClientPlayConnectionEvents.DISCONNECT")
                        && clientInitializer.contains("SaveSafety.suppressDirtyWrites(true)"));
    }
}
