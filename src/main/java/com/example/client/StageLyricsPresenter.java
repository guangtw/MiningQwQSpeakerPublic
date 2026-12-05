package com.example.client;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.LyricData;
import com.example.audio.NeteaseMusicAPI;
import com.example.block.MusicConsoleBlockEntity;
import com.example.network.StageLyricsSyncPacket;
import com.example.util.StageLyricsUrls;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 巨幕歌词：服务端 {@link StageLyricsSyncPacket} 驱动，各客户端本地拉 LRC + 渲染 HTML。
 * <p>
 * 舞台权威 URL 使用 {@link StageLyricsUrls#MARKER_URL}（联机安全），不写本机 file://。
 */
public final class StageLyricsPresenter {
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicLong APPLIED_TOKEN = new AtomicLong(-1L);

    private static volatile boolean sessionActive;
    private static volatile BlockPos sessionConsole;
    private static volatile String sessionSongId = "";
    private static volatile boolean sessionPlaying;
    private static volatile long sessionPositionMs;
    private static volatile long sessionDurationMs;
    private static volatile String sessionTitle = "";
    private static volatile String sessionArtist = "";

    private StageLyricsPresenter() {
    }

    public static boolean isBusy() {
        return IN_FLIGHT.get();
    }

    public static boolean isSessionActive() {
        return sessionActive;
    }

    /**
     * 用户点「一键歌词」：只发 C2S（由调用方发 SHOW_STAGE_LYRICS），此处可作本地乐观提示。
     * 真正渲染等 S2C {@link #onServerSync}。
     */
    public static void requestShow(BlockPos consolePos, @Nullable Consumer<String> status) {
        if (status != null) {
            status.accept("正在请求歌词同步…");
        }
        // 本地先解析一次作提示；最终以服务端包为准
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.world != null && consolePos != null) {
            var be = LoadedWorldAccess.getBlockEntity(client.world, consolePos);
            if (be instanceof MusicConsoleBlockEntity console) {
                ResolvedSong song = resolveCurrentSong(console, null, null);
                if (song != null && status != null) {
                    status.accept("正在获取歌词 · " + trim(song.title, 24) + "…");
                }
            }
        }
    }

    /** 服务端歌词同步包（全客户端） */
    public static void onServerSync(StageLyricsSyncPacket packet) {
        if (packet == null) {
            return;
        }
        if (!packet.active() || packet.songId() == null || packet.songId().isBlank()) {
            sessionActive = false;
            sessionConsole = packet.consolePos();
            sessionSongId = "";
            return;
        }

        long token = packet.syncToken();
        // 同 token 且曲目/播放态未变则跳过（避免刷包）
        if (token > 0 && token == APPLIED_TOKEN.get()
                && Objects.equals(sessionSongId, packet.songId())
                && sessionPlaying == packet.playing()
                && sessionActive) {
            // 仍更新进度锚点（暂停/续播后 position 可能变）
            if (Math.abs(sessionPositionMs - packet.positionMs()) < 400
                    && Objects.equals(sessionTitle, packet.title())) {
                return;
            }
        }

        sessionActive = true;
        sessionConsole = packet.consolePos();
        sessionSongId = packet.songId() != null ? packet.songId() : "";
        sessionPlaying = packet.playing();
        sessionPositionMs = Math.max(0L, packet.positionMs());
        sessionDurationMs = Math.max(0L, packet.durationMs());
        sessionTitle = safeTitle(packet.title(), sessionSongId);
        sessionArtist = packet.artist() != null ? packet.artist().trim() : "";

        applyRender(sessionSongId, sessionTitle, sessionArtist,
                sessionPositionMs, sessionDurationMs, sessionPlaying, token, null,
                packet.lrc(), packet.tlyric());
    }

    /**
     * 客户端在 AudioState 变化时：若舞台处于歌词模式则跟进切歌/暂停。
     * 作为 S2C 歌词包的兜底（中途进房、丢包等）。
     */
    public static void onLocalAudioStateHint(BlockPos consolePos, MusicConsoleBlockEntity be) {
        if (be == null || consolePos == null) {
            return;
        }
        // 仅当舞台 URL 仍是歌词短协议时跟进；用户改推网页后立即停跟
        if (!StageLyricsUrls.isLyricsUrl(be.getStageScreenUrl())) {
            if (sessionActive && consolePos.equals(sessionConsole)) {
                sessionActive = false;
                sessionSongId = "";
            }
            return;
        }

        ResolvedSong song = resolveCurrentSong(be, null, null);
        if (song == null) {
            return;
        }

        boolean playing = be.isPlaying();
        long pos = be.getDisplayPlayProgress();
        long dur = Math.max(0L, be.getTotalDuration());
        if (dur <= 0L) {
            dur = song.durationMs;
        }

        boolean songChanged = !Objects.equals(sessionSongId, song.songId);
        boolean playChanged = sessionPlaying != playing;
        if (!sessionActive && StageLyricsUrls.isLyricsUrl(be.getStageScreenUrl())) {
            songChanged = true; // 首次附着
        }
        if (!songChanged && !playChanged) {
            // 仅进度推进时不重载整页（HTML 内自走时间轴）；暂停/续播需要重载以冻结/推进
            return;
        }

        String title = safeTitle(song.title, song.songId);
        String artist = song.artist != null ? song.artist : "";
        sessionActive = true;
        sessionConsole = consolePos;
        sessionSongId = song.songId;
        sessionPlaying = playing;
        sessionPositionMs = pos;
        sessionDurationMs = dur;
        sessionTitle = title;
        sessionArtist = artist;

        long token = System.currentTimeMillis();
        applyRender(song.songId, title, artist, pos, dur, playing, token, null, "", "");
    }

    public static LyricData resolveLyricPayload(String songId, String title, String artist,
            String packetLrc, String packetTlyric, @Nullable LyricData fetched) {
        if (packetLrc != null && !packetLrc.isBlank()) {
            LyricData fromPacket = LyricData.fromLrc(songId, title, artist, packetLrc, packetTlyric);
            if (!fromPacket.isEmpty()) {
                return fromPacket;
            }
        }
        return fetched != null ? fetched : LyricData.empty(songId, title, artist);
    }

    private static void applyRender(String songId, String title, String artist,
            long positionMs, long durationMs, boolean playing, long token,
            @Nullable Consumer<String> status, String packetLrc, String packetTlyric) {
        if (songId == null || songId.isBlank() || !songId.matches("^\\d{6,}$")) {
            if (status != null) {
                status.accept("本地曲暂不支持在线歌词");
            }
            return;
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            // 忙时合并：用新 token 排队一次
            final String sid = songId;
            final String t = title;
            final String a = artist;
            final long p = positionMs;
            final long d = durationMs;
            final boolean pl = playing;
            final long tk = token;
            CompletableFuture.runAsync(() -> {
                try {
                    Thread.sleep(120);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                MinecraftClient c = MinecraftClient.getInstance();
                if (c != null) {
                    c.execute(() -> applyRender(sid, t, a, p, d, pl, tk, status, packetLrc, packetTlyric));
                }
            });
            return;
        }

        final String sid = songId;
        final String tTitle = safeTitle(title, songId);
        final String tArtist = artist != null ? artist : "";
        final long pos = Math.max(0L, positionMs);
        final long dur = Math.max(0L, durationMs);
        final boolean play = playing;
        final long applyToken = token;

        if (status != null) {
            status.accept("正在获取歌词 · " + trim(tTitle, 24) + "…");
        }

        final String packetBody = packetLrc;
        final String packetTranslation = packetTlyric;
        CompletableFuture
                .supplyAsync(() -> {
                    LyricData fetched = (packetBody != null && !packetBody.isBlank())
                            ? null
                            : NeteaseMusicAPI.fetchLyric(sid, tTitle, tArtist);
                    return resolveLyricPayload(sid, tTitle, tArtist, packetBody, packetTranslation, fetched);
                })
                .whenComplete((data, err) -> {
                    MinecraftClient client = MinecraftClient.getInstance();
                    if (client == null) {
                        IN_FLIGHT.set(false);
                        return;
                    }
                    client.execute(() -> {
                        try {
                            if (err != null) {
                                MiningQwQMod.LOGGER.warn("[StageLyrics] fetch failed: {}", err.toString());
                                if (status != null) {
                                    status.accept("歌词获取失败: " + shortErr(err));
                                }
                                return;
                            }
                            // 以请求时的元数据为准，避免空名落到「未知歌曲」
                            LyricData lyric = data != null
                                    ? new LyricData(sid, tTitle, tArtist, data.lines, data.hasTranslation)
                                    : LyricData.empty(sid, tTitle, tArtist);
                            if (lyric.title == null || lyric.title.isBlank()
                                    || "未知歌曲".equals(lyric.title)) {
                                lyric = new LyricData(sid, tTitle, tArtist, lyric.lines, lyric.hasTranslation);
                            }
                            String nav = writeAndNavigate(lyric, pos, play, dur);
                            if (nav == null) {
                                if (status != null) {
                                    status.accept("歌词页加载失败");
                                }
                                return;
                            }
                            APPLIED_TOKEN.set(applyToken);
                            if (status != null) {
                                if (lyric.isEmpty()) {
                                    status.accept("已展示（无歌词）· " + trim(tTitle, 20));
                                } else {
                                    status.accept("歌词已推送到巨幕 · " + lyric.lines.size() + " 行");
                                }
                            }
                        } finally {
                            IN_FLIGHT.set(false);
                        }
                    });
                });
    }

    private static String writeAndNavigate(LyricData lyric, long positionMs, boolean playing, long durationMs) {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.runDirectory == null) {
                return null;
            }
            Path dir = client.runDirectory.toPath().resolve("miningqwq").resolve("lyrics");
            Files.createDirectories(dir);
            Path htmlFile = dir.resolve("stage-lyrics.html");
            String html = StageLyricsHtml.build(lyric, positionMs, playing, durationMs);
            byte[] htmlBytes = html.getBytes(StandardCharsets.UTF_8);
            Files.write(htmlFile, htmlBytes);

            String dataUrl = "data:text/html;charset=utf-8;base64,"
                    + Base64.getEncoder().encodeToString(htmlBytes);
            String fileUrl = htmlFile.toAbsolutePath().toUri().toString() + "?t=" + System.currentTimeMillis();
            String navigateUrl = dataUrl.length() < 380_000 ? dataUrl : fileUrl;
            StageBrowserHub.navigate(navigateUrl);
            MiningQwQMod.LOGGER.info("[StageLyrics] navigated via {} title={} playing={}",
                    navigateUrl.startsWith("data:") ? "data" : "file",
                    trim(lyric != null ? lyric.title : "", 24), playing);
            // 返回短协议标记（供 UI 显示），不是 file://
            return StageLyricsUrls.MARKER_URL;
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageLyrics] write/navigate failed: {}", t.toString());
            return null;
        }
    }

    /**
     * 解析当前曲：优先队列 + 曲库；回退 sourceUrl 中的网易 id；
     * 可用 {@code preferredTitle}/{@code preferredArtist} 覆盖（来自服务端包）。
     */
    public static ResolvedSong resolveCurrentSong(MusicConsoleBlockEntity be,
            @Nullable String preferredTitle, @Nullable String preferredArtist) {
        if (be == null) {
            return null;
        }
        String songId = null;
        String title = "";
        String artist = "";
        long durationMs = 0L;

        int idx = be.getCurrentQueueIndex();
        List<String> queue = be.getPlayQueue();
        if (idx >= 0 && queue != null && idx < queue.size()) {
            songId = queue.get(idx);
            NeteaseMusicAPI.SongInfo info = be.getSongInfo(songId);
            if (info != null) {
                if (info.name != null && !info.name.isBlank()) {
                    title = info.name.trim();
                }
                if (info.artist != null && !info.artist.isBlank()) {
                    artist = info.artist.trim();
                }
                if (info.duration > 0L) {
                    durationMs = info.duration;
                }
            }
        }

        if (songId == null || songId.isBlank()) {
            String source = be.getCurrentAudioSource();
            String url = be.getSourceUrl();
            // currentAudioSource 常为 "netease"，真正 id 在 sourceUrl
            String fromUrl = NeteaseMusicAPI.extractSongIdFromUrl(url);
            if (fromUrl != null && !fromUrl.isBlank()) {
                songId = fromUrl;
            } else if (source != null && source.matches("^\\d{6,}$")) {
                songId = source.trim();
            } else if (url != null && url.matches("^\\d{6,}$")) {
                songId = url.trim();
            }
            if (songId != null) {
                NeteaseMusicAPI.SongInfo info = be.getSongInfo(songId);
                if (info != null) {
                    if (title.isBlank() && info.name != null) {
                        title = info.name.trim();
                    }
                    if (artist.isBlank() && info.artist != null) {
                        artist = info.artist.trim();
                    }
                    if (durationMs <= 0L && info.duration > 0L) {
                        durationMs = info.duration;
                    }
                }
            }
        }

        if (songId == null || songId.isBlank()) {
            return null;
        }

        if (preferredTitle != null && !preferredTitle.isBlank()) {
            title = preferredTitle.trim();
        }
        if (preferredArtist != null && !preferredArtist.isBlank()) {
            artist = preferredArtist.trim();
        }
        title = safeTitle(title, songId);
        if (durationMs <= 0L) {
            durationMs = Math.max(0L, be.getTotalDuration());
        }
        return new ResolvedSong(songId, title, artist, durationMs);
    }

    private static String safeTitle(String title, String songId) {
        if (title != null) {
            String t = title.trim();
            if (!t.isEmpty() && !"未知歌曲".equals(t)) {
                return t;
            }
        }
        if (songId != null && songId.matches("^\\d{6,}$")) {
            return "网易云 " + songId;
        }
        return "未知歌曲";
    }

    private static String shortErr(Throwable err) {
        Throwable c = err;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        String m = c.getMessage();
        if (m == null || m.isBlank()) {
            m = c.getClass().getSimpleName();
        }
        return trim(m, 40);
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public record ResolvedSong(String songId, String title, String artist, long durationMs) {
    }
}
