package com.example.screen;

import com.example.audio.*;
import com.example.network.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.util.math.BlockPos;
import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

final class ConsoleDiscovery {
    private final MusicConsoleScreen desk;
    private final MusicConsoleScreenHandler handler;
    private final MinecraftClient client = MinecraftClient.getInstance();
    private final TextFieldWidget onlineSearchField;
    private CompletableFuture<?> importTask, onlineSearchTask;
    private static final int ONLINE_SEARCH_PAGE_SIZE = 20;
    final List<NeteaseMusicAPI.SongInfo> onlineSearchResults = new ArrayList<>();
    private int onlineSearchOffset, onlineSearchTotal;
    private String onlineSearchKeyword = "";
    boolean onlineSearchHasMore, onlineSearching, loading;

    ConsoleDiscovery(MusicConsoleScreen desk, MusicConsoleScreenHandler handler, TextFieldWidget field) {
        this.desk = desk;
        this.handler = handler;
        this.onlineSearchField = field;
    }

    void clearResults() {
        if (onlineSearchTask!=null) onlineSearchTask.cancel(true);
        onlineSearchResults.clear();
        onlineSearching=onlineSearchHasMore=false;
        onlineSearchKeyword="";
    }

    void close() {
        if (importTask != null) importTask.cancel(true);
        if (onlineSearchTask != null) onlineSearchTask.cancel(true);
        loading = onlineSearching = false;
    }

    private String formatTime(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format("%02d:%02d", min, sec);
    }

    String actionLabel() {
        String input=ConsoleInput.unquote(onlineSearchField.getText());
        if (input.matches("^(?:[A-Za-z]:[\\\\/]|/).*")) return "本机文件";
        if (looksLikeNeteasePlaylistInput(input)) return "导入歌单";
        if (URL_IN_TEXT_PATTERN.matcher(input).find()) return "导入链接";
        return "搜索";
    }

    void submit() {
        String input = ConsoleInput.unquote(onlineSearchField.getText());
        if (input.matches("^(?:[A-Za-z]:[\\\\/]|/).*")) {
            importLocal();
        } else if (URL_IN_TEXT_PATTERN.matcher(input).find()) importNetease();
        else submitOnlineSearch(false);
    }

    private void showStatus(String text) { desk.showStatus(text); }

    private static final Pattern DIRECT_AUDIO_URL_PATTERN = Pattern.compile(
            "^https?://.+\\.(mp3|wav|ogg|flac|aac|m4a|wma)(?:\\?.*)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_IN_TEXT_PATTERN = Pattern.compile(
            "(https?://[^\\s]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_SONG_ID_HINT_PATTERN = Pattern.compile(
            "(?:[?&#]id=\\d+|/song/\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_PLAYLIST_HINT_PATTERN = Pattern.compile(
            "(?:/playlist|/songlist|#/playlist|#/songlist|playlist\\?id=|songlist\\?id=)",
            Pattern.CASE_INSENSITIVE);
    void submitOnlineSearch(boolean loadMore) {
        String keyword = onlineSearchField != null ? onlineSearchField.getText() : "";
        keyword = keyword != null ? keyword.trim() : "";
        if (keyword.isEmpty()) {
            showStatus("请输入搜索关键词");
            return;
        }
        if (onlineSearching) {
            showStatus("搜索进行中…");
            return;
        }
        if (loadMore && !onlineSearchHasMore) {
            showStatus("没有更多结果");
            return;
        }

        if (!loadMore) {
            onlineSearchKeyword = keyword;
            onlineSearchOffset = 0;
            onlineSearchResults.clear();
            onlineSearchTotal = 0;
            onlineSearchHasMore = false;
        } else if (!keyword.equals(onlineSearchKeyword) && !onlineSearchKeyword.isBlank()) {
            // 加载更多沿用上次关键词
            keyword = onlineSearchKeyword;
            if (onlineSearchField != null) {
                onlineSearchField.setText(keyword);
            }
        } else {
            onlineSearchKeyword = keyword;
        }

        final String query = onlineSearchKeyword;
        final int offset = loadMore ? onlineSearchOffset : 0;
        final boolean append = loadMore;
        NeteaseSourceMode mode = NeteaseAudioSourceConfig.get().getMode();
        String pathHint = mode == NeteaseSourceMode.ACCOUNT_BRIDGE ? "网易账号直连" : "中转API";

        onlineSearching = true;
        loading = true;
        showStatus("搜索中 (" + pathHint + ")…");

        if (onlineSearchTask != null && !onlineSearchTask.isDone()) {
            onlineSearchTask.cancel(true);
        }

        onlineSearchTask = NeteaseMusicAPI.searchSongsAsync(query, ONLINE_SEARCH_PAGE_SIZE, offset)
                .orTimeout(20, TimeUnit.SECONDS)
                .whenComplete((result, error) -> {
                    if (client == null) {
                        onlineSearching = false;
                        loading = false;
                        return;
                    }
                    client.execute(() -> {
                        onlineSearching = false;
                        loading = false;
                        onlineSearchTask = null;
                        if (error != null) {
                            Throwable cause = unwrap(error);
                            if (cause instanceof CancellationException) {
                                showStatus("搜索已取消");
                                return;
                            }
                            String msg = cause != null && cause.getMessage() != null
                                    ? cause.getMessage()
                                    : "搜索失败";
                            showStatus(trim("搜索失败: " + msg.replace('\n', ' '), 28));
                            return;
                        }
                        if (result == null) {
                            showStatus("搜索无结果");
                            return;
                        }
                        if (!append) {
                            onlineSearchResults.clear();
                        }
                        if (result.songs != null) {
                            for (NeteaseMusicAPI.SongInfo song : result.songs) {
                                if (song == null || song.id == null || song.id.isBlank()) {
                                    continue;
                                }
                                boolean exists = false;
                                for (NeteaseMusicAPI.SongInfo existing : onlineSearchResults) {
                                    if (song.id.equals(existing.id)) {
                                        exists = true;
                                        break;
                                    }
                                }
                                if (!exists) {
                                    onlineSearchResults.add(song);
                                }
                            }
                        }
                        onlineSearchTotal = Math.max(result.totalCount, onlineSearchResults.size());
                        onlineSearchOffset = offset + (result.songs == null ? 0 : result.songs.size());
                        onlineSearchHasMore = result.hasMore
                                && onlineSearchResults.size() < Math.max(result.totalCount, onlineSearchResults.size() + 1);
                        // 本页不足一页则没有更多
                        if (result.songs == null || result.songs.size() < ONLINE_SEARCH_PAGE_SIZE) {
                            onlineSearchHasMore = false;
                        }
                        if (onlineSearchResults.isEmpty()) {
                            showStatus("无结果: " + trim(query, 12) + " [" + pathHint + "]");
                        } else {
                            showStatus("找到 " + onlineSearchResults.size()
                                    + (onlineSearchTotal > onlineSearchResults.size()
                                    ? "/" + onlineSearchTotal : "")
                                    + " 首 [" + pathHint + "]");
                        }
                    });
                });
    }

    private void importNetease() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        String url = onlineSearchField != null ? onlineSearchField.getText().trim() : "";
        if (url.isEmpty()) {
            showStatus("请输入网易云链接");
            return;
        }

        if (loading && importTask != null && !importTask.isDone()) {
            importTask.cancel(true);
            showStatus("已取消上次解析，重新尝试");
        }

        url = extractPrimaryUrl(url);
        if (!com.example.util.MediaReferences.shareable(url)) {
            showStatus("请使用公开曲目链接，勿粘贴临时授权地址");
            return;
        }
        if (looksLikeNeteasePlaylistInput(url)) {
            loading = true;
            ImportNeteasePlaylistPacket.send(consolePos, url);
            if (onlineSearchField != null) {
                onlineSearchField.setText("");
            }
            showStatus("已提交歌单导入请求");
            return;
        }

        NeteaseMusicAPI.SongInfo directSong = tryBuildDirectAudioSong(url);
        if (directSong != null) {
            loading = true;
            showStatus("直链检测中...");

            CompletableFuture<Long> directDurationTask = NeteaseMusicAPI.probeAudioDurationAsync(directSong.playUrl)
                    .orTimeout(10, TimeUnit.SECONDS);
            importTask = directDurationTask;

            directDurationTask.whenComplete((duration, error) -> {
                if (client == null) {
                    loading = false;
                    return;
                }

                client.execute(() -> {
                    loading = false;
                    importTask = null;

                    if (error != null) {
                        Throwable cause = unwrap(error);
                        if (cause instanceof CancellationException) {
                            showStatus("解析已取消");
                            return;
                        }
                        if (isExpiredDirectLinkError(cause)) {
                            showStatus("链接已失效");
                            return;
                        }
                        if (cause instanceof TimeoutException) {
                            showStatus("时长探测超时，按未知时长导入");
                        } else {
                            showStatus("时长探测失败，按未知时长导入");
                        }
                    } else if (duration != null && duration > 0) {
                        directSong.duration = duration;
                    }

                    AddSongPacket.send(consolePos, directSong);
                    if (onlineSearchField != null) {
                        onlineSearchField.setText("");
                    }

                    if (directSong.duration > 0) {
                        int ms = (int) Math.min(Integer.MAX_VALUE, directSong.duration);
                        showStatus("直链已导入，时长 " + formatTime(ms));
                    } else {
                        showStatus("直链已导入，时长未知");
                    }
                });
            });
            return;
        }

        loading = true;
        showStatus("开始解析");

        CompletableFuture<NeteaseMusicAPI.SongInfo> neteaseTask = NeteaseMusicAPI.validateAndFetchSongAsync(url)
                .orTimeout(20, TimeUnit.SECONDS);
        importTask = neteaseTask;

        neteaseTask.whenComplete((info, error) -> {
            if (client == null) {
                loading = false;
                return;
            }

            client.execute(() -> {
                loading = false;
                importTask = null;

                if (error != null) {
                    Throwable cause = unwrap(error);
                    showStatus(buildImportErrorMessage(cause));
                    return;
                }

                if (info == null) {
                    showStatus("链接无效");
                    return;
                }

                AddSongPacket.send(consolePos, info);
                if (onlineSearchField != null) {
                    onlineSearchField.setText("");
                }
                showStatus("已发送，等待同步");
            });
        });
    }

    private void importLocal() {
        try {
            var file = java.nio.file.Path.of(ConsoleInput.unquote(onlineSearchField.getText()));
            if (!file.isAbsolute() || file.toString().startsWith("\\\\")) {
                showStatus("请选择本机文件");
                return;
            }
            com.example.stagelink.StageClient.importFiles(handler.getConsolePos(),java.util.List.of(file));
            onlineSearchField.setText("");
        } catch (java.nio.file.InvalidPathException invalid) {
            showStatus("无效的音频路径");
        }
    }

    private boolean looksLikeNeteasePlaylistInput(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        String candidate = extractPrimaryUrl(input);
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String normalized = candidate.toLowerCase(Locale.ROOT);
        if (!(normalized.contains("music.163.com")
                || normalized.contains("163cn.tv")
                || normalized.contains("y.music.163.com"))) {
            return false;
        }
        return NETEASE_PLAYLIST_HINT_PATTERN.matcher(normalized).find();
    }

    private NeteaseMusicAPI.SongInfo tryBuildDirectAudioSong(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }

        String candidateUrl = extractPrimaryUrl(url);
        if (candidateUrl == null || !DIRECT_AUDIO_URL_PATTERN.matcher(candidateUrl).matches()) {
            return null;
        }

        URI uri;
        try {
            uri = URI.create(candidateUrl);
        } catch (Exception e) {
            return null;
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return null;
        }

        String hostLower = host.toLowerCase(Locale.ROOT);
        boolean isNeteaseDomain = hostLower.contains("music.163.com")
                || hostLower.contains("music.126.net")
                || hostLower.equals("163cn.tv");
        if (isNeteaseDomain && NETEASE_SONG_ID_HINT_PATTERN.matcher(candidateUrl).find()) {
            // 标准网易歌曲页 / outer-url(id=...) 仍走 NeteaseMusicAPI，保留歌名和歌手元数据。
            return null;
        }

        String path = uri.getPath() != null ? uri.getPath() : "";
        String fileName = path;
        int slash = fileName.lastIndexOf('/');
        if (slash >= 0 && slash < fileName.length() - 1) {
            fileName = fileName.substring(slash + 1);
        }
        if (fileName.isBlank()) {
            fileName = "网络歌曲";
        } else {
            fileName = URLDecoder.decode(fileName, StandardCharsets.UTF_8);
        }

        NeteaseMusicAPI.SongInfo song = new NeteaseMusicAPI.SongInfo();
        song.id = "url_" + Integer.toUnsignedString(candidateUrl.hashCode()) + "_" + System.currentTimeMillis();
        song.name = fileName;
        song.artist = isNeteaseDomain ? "网易云音乐" : "网络直链";
        song.album = host;
        song.playUrl = candidateUrl;
        song.duration = 0;
        return song;
    }

    private String extractPrimaryUrl(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }

        String trimmed = input.trim();

        var matcher = URL_IN_TEXT_PATTERN.matcher(trimmed);
        if (!matcher.find()) {
            return null;
        }

        return trimTrailingPunctuation(matcher.group(1));
    }

    private String trimTrailingPunctuation(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }

        return url.replaceAll("[)）】】,，。！!？?;；]+$", "");
    }

    private String trim(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen - 1) + "...";
    }

    private Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private String buildImportErrorMessage(Throwable cause) {
        if (cause instanceof TimeoutException) {
            return "解析超时，请重试";
        }
        if (cause instanceof CancellationException) {
            return "解析已取消";
        }
        if (cause instanceof NeteaseMusicAPI.UnplayableTrackException) {
            String message = cause.getMessage();
            if (message != null && message.contains("404")) {
                return "该歌曲当前不可播放（外链404）";
            }
            return "该歌曲当前不可播放";
        }
        if (isExpiredDirectLinkError(cause)) {
            return "链接已失效";
        }
        if (cause == null) {
            return "导入失败";
        }

        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            return "导入失败: " + cause.getClass().getSimpleName();
        }

        return "导入失败: " + trim(message.replace('\n', ' ').replace('\r', ' '), 18);
    }

    private boolean isExpiredDirectLinkError(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof NeteaseMusicAPI.DirectLinkExpiredException) {
                return true;
            }

            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toUpperCase(Locale.ROOT);
                if (normalized.contains("HTTP 403") || normalized.contains("403 FORBIDDEN")) {
                    return true;
                }
            }

            current = current.getCause();
        }
        return false;
    }

    public void onPlaylistImportProgress(com.example.network.PlaylistImportProgressPacket packet) {
        if (packet == null) {
            return;
        }

        String phase = packet.phase() != null ? packet.phase().toLowerCase(Locale.ROOT) : "";
        boolean done = phase.contains("done") || phase.contains("success") || phase.contains("finish")
                || phase.contains("complete") || phase.contains("fail") || phase.contains("error");
        loading = !done;

        int total = Math.max(packet.total(), packet.success() + packet.failed());
        if (!done) {
            showStatus("歌单导入中: " + packet.success() + "/" + Math.max(1, total));
            return;
        }

        if (packet.failed() > 0) {
            showStatus("歌单导入完成: 成功 " + packet.success() + "，失败 " + packet.failed());
        } else {
            showStatus("歌单导入完成: " + Math.max(packet.success(), packet.total()));
        }
        RequestSongListPacket.send(handler.getConsolePos());
    }

}
