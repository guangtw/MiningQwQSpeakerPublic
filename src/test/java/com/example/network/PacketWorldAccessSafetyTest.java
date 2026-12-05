package com.example.network;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

public class PacketWorldAccessSafetyTest {
    @Test
    public void screenInputPacketBytecodeHasNoClientTypes() throws IOException {
        try (var input = getClass().getResourceAsStream("/com/example/network/ScreenInputPacket.class")) {
            assertNotNull("Compiled ScreenInputPacket", input);
            String classFile = new String(input.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse("Dedicated-server verification can load client-only types from synthetic lambdas",
                    classFile.contains("net/minecraft/client/"));
            assertFalse("Client networking belongs in the client-only handler",
                    classFile.contains("net/fabricmc/fabric/api/client/"));
        }
    }

    @Test
    public void packetHandlersNeverForceLoadClientSuppliedChunks() throws IOException {
        Path network = Path.of("src/main/java/com/example/network");
        try (Stream<Path> files = Files.list(network)) {
            for (Path file : files.filter(path -> path.toString().endsWith("Packet.java")).toList()) {
                String source = Files.readString(file);
                assertFalse(file + " must use LoadedWorldAccess for BlockEntity lookup",
                        source.contains("world.getBlockEntity("));
                assertFalse(file + " must not use the loading World.getChunk overload",
                        source.contains("world.getChunk("));
                assertFalse(file + " client handler must also avoid loading remote chunks",
                        source.contains("client().world.getBlockEntity("));
            }
        }
    }
}
