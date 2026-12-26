package com.example.audio;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MultiplayerPlaybackRecoveryInvariantTest {
    private static final Path CONSOLE = Path.of(
            "src/main/java/com/example/block/MusicConsoleBlockEntity.java");
    private static final Path MANAGER = Path.of(
            "src/main/java/com/example/audio/ConcertAudioManager.java");
    private static final Path NETEASE_API = Path.of(
            "src/main/java/com/example/audio/NeteaseMusicAPI.java");
    private static final Path AUDIO_PLAYER = Path.of(
            "src/main/java/com/example/audio/AudioPlayer.java");

    @Test
    public void joiningPlayerReceivesPerSpeakerPlaybackInstructions() throws Exception {
        String source = Files.readString(CONSOLE);
        String method = methodBody(source,
                "public void syncPlaybackToPlayer(ServerPlayerEntity player)");

        assertTrue("AudioStatePacket alone cannot create client speaker voices",
                method.contains("syncSpeakersToPlayer(player, playerSpeakers)")
                        && methodBody(source, "public void syncSpeakersToPlayer(").contains("SpeakerPlayPacket.sendToPlayer("));
    }

    @Test
    public void serverReplaysSharedUrlsBeforeJoinPlaybackState() throws Exception {
        String source = Files.readString(MANAGER);
        String method = methodBody(source,
                "public static void onPlayerJoined(ServerPlayerEntity player)");

        assertFalse("a joining listener must never receive the previous songs",
                source.contains("sharedPlayUrls.snapshot("));
        String prepare = "prepareSharedPlayUrlForListener(world, console.getSourceUrl(), player)";
        assertTrue("late join must refresh a shared URL that expired during long playback",
                method.contains("if (console.isPlaying())") &&
                        method.indexOf(prepare) > method.indexOf("if (console.isPlaying())"));
        assertTrue("shared URL preparation must happen before per-speaker playback sync",
                method.indexOf(prepare) < method.indexOf("console.syncPlaybackToPlayer(player)"));
        String lookup = methodBody(source, "private static void prepareSharedPlayUrlForListener(");
        assertTrue("refresh must still use a retained link or contact an opted-in provider",
                lookup.contains("sharedPlayUrls.get(") && lookup.contains("send(listener, packet)")
                        && lookup.contains("sharedPlayUrls.request("));
    }

    @Test
    public void startAndResumePrepareSharedPlaybackUrl() throws Exception {
        String source = Files.readString(CONSOLE);
        String request = methodBody(source, "public void startPlayback()");
        String start = methodBody(source, "private void startPlayback(long anchor)");
        assertTrue("ordinary playback must enter the same scheduler",request.contains("startPlayback(0)"));
        assertTrue("show playback must share the scheduler",
                methodBody(source, "public boolean locateShowSong(").contains("startPlayback(when)"));
        String resume = methodBody(source, "public void resumePlayback()");

        assertTrue("new playback must request or replay a shared full URL",
                start.contains("prepareSharedPlayUrlForPlayback(serverWorld, sourceUrl)"));
        assertTrue("resumed playback must request or replay a shared full URL",
                resume.contains("prepareSharedPlayUrlForPlayback(serverWorld, sourceUrl)"));
    }

    @Test
    public void circuitOpenAccountCacheStillAnswersShareRequest() throws Exception {
        String source = Files.readString(NETEASE_API);
        String method = methodBody(source,
                "private static String fetchSongPlayUrlAccountBridge(String songId, NeteaseAudioSourceConfig config)");

        assertTrue("a usable account cache must be shared even while fresh resolution is circuit-open",
                method.contains("SharedPlayUrlPacket.share("));
    }

    @Test
    public void peerWaitsForSharedFullUrlBeforeAcceptingAnUnverifiedCache() throws Exception {
        String method = methodBody(Files.readString(AUDIO_PLAYER),
                "public File resolveNeteaseToCacheFile()");
        int fullCache = method.indexOf("return reuseNeteaseCache(fullCache, backoffKey)");
        int sharedWait = method.indexOf("SharedPlayUrlCache.awaitExpected(");
        int fullDownload = method.indexOf("downloadShared(shared.url())");
        int anonymousCache = method.indexOf("policy.acceptCachedFile(false)");

        assertTrue("a verified full cache must play without waiting for a URL",
                fullCache >= 0 && sharedWait > fullCache);
        assertTrue("a requested full URL must be tried before an unverified cache can play",
                fullDownload > sharedWait && anonymousCache > fullDownload);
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
