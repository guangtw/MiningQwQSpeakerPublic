package com.example.audio;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConcertAudioManagerWorldAccessSafetyTest {
    private static final Path MANAGER = Path.of(
            "src/main/java/com/example/audio/ConcertAudioManager.java");
    private static final Path MOD = Path.of(
            "src/main/java/com/example/MiningQwQMod.java");

    @Test
    public void startupKeepsRegistrationsCreatedDuringSpawnPreparation() throws IOException {
        String manager = Files.readString(MANAGER);
        String mod = Files.readString(MOD);

        assertTrue("runtime indexes must be reset before spawn chunks start loading",
                mod.contains("ConcertAudioManager.onServerStarting(server)"));
        assertFalse("SERVER_STARTED is after spawn preparation and must not erase BE registrations",
                methodBody(manager, "public static void onServerStarted(MinecraftServer minecraftServer)")
                        .contains(".clear()"));
    }

    @Test
    public void blockEntityRegistrationNeverScansOrLoadsChunks() throws IOException {
        String source = Files.readString(MANAGER);
        String registerSpeaker = methodBody(source,
                "public static void registerSpeaker(SpeakerBlockEntity speaker)");

        assertFalse("setWorld/cancelRemoval call registerSpeaker while a chunk future is incomplete",
                registerSpeaker.contains("tryAttachSpeakerToActiveConsole("));
        assertFalse("manager queries must use an already-loaded chunk lookup",
                source.contains("world.getChunk("));
        assertFalse("World.getBlockEntity force-loads a FULL chunk",
                source.contains("world.getBlockEntity("));
    }

    @Test
    public void clientOrientationAndDelayUseOneLoadedColumn() throws IOException {
        String manager = Files.readString(Path.of("src/main/java/com/example/audio/ClientConcertAudioManager.java"));
        String read = methodBody(manager, "private void pushRadiatorToSoundfield(BlockPos speakerPos, SpeakerSpatialState spatial,BlockPos owner)");
        assertTrue(read.contains("LoadedWorldAccess.getChunk("));
        assertTrue(read.contains("chunk.getBlockEntity(speakerPos)"));
        assertTrue(read.contains("chunk.getBlockState(speakerPos)"));
        assertFalse(read.contains("world.getBlockState("));
    }

    @Test
    public void deviceIndexesRetainDimensionIdentity() throws IOException {
        String source = Files.readString(MANAGER);

        assertTrue("BlockPos alone is ambiguous across dimensions",
                source.contains("Map<RegistryKey<World>, Set<BlockPos>> activeConsoles"));
        assertTrue("BlockPos alone is ambiguous across dimensions",
                source.contains("Map<RegistryKey<World>, Set<BlockPos>> registeredSpeakers"));
    }

    private static String methodBody(String source, String signature) {
        int signatureStart = source.indexOf(signature);
        assertTrue("missing method: " + signature, signatureStart >= 0);
        int bodyStart = source.indexOf('{', signatureStart + signature.length());
        assertTrue("missing method body: " + signature, bodyStart >= 0);
        int depth = 0;
        for (int i = bodyStart; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return source.substring(bodyStart + 1, i);
            }
        }
        throw new AssertionError("unterminated method body: " + signature);
    }
}
