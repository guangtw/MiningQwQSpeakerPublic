package com.example.block;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MusicConsoleNearestBindingInvariantTest {
    private static final Path CONSOLE = Path.of(
            "src/main/java/com/example/block/MusicConsoleBlockEntity.java");
    private static final Path MANAGER = Path.of(
            "src/main/java/com/example/audio/ConcertAudioManager.java");

    @Test
    public void playbackIsNotRejectedByControllerConflict() throws Exception {
        String source = Files.readString(CONSOLE);
        assertFalse("nearest binding must not refuse startPlayback for a second console",
                methodBody(source, "public void startPlayback()").contains("hasControllerConflict()"));
        assertFalse("nearest binding must not refuse resumePlayback for a second console",
                methodBody(source, "public void resumePlayback()").contains("hasControllerConflict()"));
        assertTrue(methodBody(source, "public boolean hasControllerConflict()").contains("return false;"));
    }

    @Test
    public void speakersBindThroughLoadedIndexAndBinder() throws Exception {
        String console = Files.readString(CONSOLE);
        String manager = Files.readString(MANAGER);
        assertTrue(methodBody(console, "private List<SpeakerBlockEntity> getAutoConnectedSpeakers()")
                .contains("ConcertAudioManager.getLoadedSpeakers(world)"));
        assertTrue(methodBody(console, "private MusicConsoleBlockEntity pickDeviceOwner(")
                .contains("SpeakerConsoleBinder.pickNearestSpeaker"));
        assertTrue(methodBody(manager, "private static void tryAttachSpeakerToActiveConsole(")
                .contains("SpeakerConsoleBinder.pickNearestSpeaker"));
        assertTrue("idle nearest console must block far playing hot-join",
                methodBody(manager, "private static void tryAttachSpeakerToActiveConsole(")
                        .contains("nearestConsole.isPlaying()"));
    }

    @Test
    public void pauseAndStopSendPerSpeakerStopPackets() throws Exception {
        String source = Files.readString(CONSOLE);
        assertTrue(methodBody(source, "public void pausePlayback()")
                .contains("StopSpeakerPacket.sendToNearbyPlayers"));
        assertTrue(methodBody(source, "public void stopPlayback()")
                .contains("StopSpeakerPacket.sendToNearbyPlayers"));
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
