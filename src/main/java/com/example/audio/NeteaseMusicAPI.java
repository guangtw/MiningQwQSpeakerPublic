package com.example.audio;

import com.example.audio.netease.EmbeddedNeteaseClient;
import com.example.audio.netease.NeteaseAccountGuard;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.util.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网易云音乐 API 客户端
 * 
 * 解析策略：
 * 1. URL 格式验证
 * 2. 分享文案 URL 提取
 * 3. 短链重定向展开
 * 4. query/fragment 双通道提取歌曲 ID
 * 5. 按官方 outer URL 生成播放地址
 * 6. 官方 detail API 补充元数据
 */
public class NeteaseMusicAPI {

    private static final Logger LOGGER = LoggerFactory.getLogger(NeteaseMusicAPI.class);

    public static class DirectLinkExpiredException extends RuntimeException {
        private final int statusCode;

        public DirectLinkExpiredException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }

    public static class UnplayableTrackException extends RuntimeException {
        public UnplayableTrackException(String message) {
            super(message);
        }
    }

    // 请求超时配置（毫秒）
    private static final int CONNECT_TIMEOUT = 10000;
    private static final int SOCKET_TIMEOUT = 15000;
    private static final int CONNECTION_REQUEST_TIMEOUT = 8000;

    static String requireRelayBaseUrl() throws IOException {
        String base = NeteaseAudioSourceConfig.get().getApiBaseUrl();
        if (base.isEmpty()) {
            throw new IOException("请先在音源设置中配置中转地址");
        }
        return base;
    }

    private static final String NETEASE_ORIGIN = "http://music.163.com";
    private static final String NETEASE_REFERER = "http://music.163.com/";
    private static final String NETEASE_USER_AGENT = String.join(" ",
            "Mozilla/5.0 (Windows NT 6.1; Win64; x64)",
            "AppleWebKit/537.36 (KHTML, like Gecko)",
            "Chrome/81.0.4044.138",
            "Safari/537.36");

    // 网易云音乐 URL 模式
    private static final Pattern NETEASE_URL_PATTERN = Pattern.compile(
            "https?://(?:(?:y\\.)?music\\.163\\.com|163cn\\.tv|(?:[a-z0-9-]+\\.)?music\\.126\\.net)/.*",
            Pattern.CASE_INSENSITIVE);

    // 从分享文本中提取 URL
    private static final Pattern URL_IN_TEXT_PATTERN = Pattern.compile(
            "(https?://[^\\s]+)",
            Pattern.CASE_INSENSITIVE);

    // 歌曲 ID 提取模式
    private static final Pattern SONG_ID_PATTERN = Pattern.compile("\\d+");

    private static final PoolingHttpClientConnectionManager CONNECTION_MANAGER = new PoolingHttpClientConnectionManager();

    // HTTP 客户端（线程安全）
    private static final CloseableHttpClient HTTP_CLIENT = HttpClients.custom()
            .setConnectionManager(CONNECTION_MANAGER)
            .setDefaultRequestConfig(RequestConfig.custom()
                    .setConnectTimeout(CONNECT_TIMEOUT)
                    .setSocketTimeout(SOCKET_TIMEOUT)
                    .setConnectionRequestTimeout(CONNECTION_REQUEST_TIMEOUT)
                    .build())
            .disableRedirectHandling() // 手动处理重定向
            .evictExpiredConnections()
            .build();

    static {
        CONNECTION_MANAGER.setMaxTotal(32);
        CONNECTION_MANAGER.setDefaultMaxPerRoute(8);
    }

    // 独立导入线程池，避免 commonPool 被其他任务占满时出现“导入卡住”体感。
    private static final ExecutorService IMPORT_EXECUTOR = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "NeteaseImportWorker");
        t.setDaemon(true);
        return t;
    });

    /**
     * 验证并获取歌曲信息
     * 
     * @param url 网易云音乐链接
     * @return 歌曲信息，失败返回 null
     */
    public static SongInfo validateAndFetchSong(String url) {
        if (url == null || url.trim().isEmpty()) {
            LOGGER.error("[NeteaseMusicAPI] URL 不能为空");
            return null;
        }

        String rawInput = url.trim();
        url = normalizeToNeteaseUrl(rawInput);

        // 支持直接输入纯数字歌曲 ID
        if (url == null && rawInput.matches("^\\d{6,}$")) {
            url = "https://music.163.com/song?id=" + rawInput;
        }

        if (url == null) {
            LOGGER.error("[NeteaseMusicAPI] 无法从输入中识别网易云链接: " + rawInput);
            return null;
        }

        // 先展开短链/跳转链接，再提取歌曲 ID
        url = resolvePossibleRedirect(url);

        // 验证 URL 格式
        if (!isValidNeteaseUrl(url)) {
            LOGGER.error("[NeteaseMusicAPI] 无效的网易云音乐链接: " + url);
            return null;
        }

        // 提取歌曲 ID
        String songId = extractSongId(url);
        if (songId == null || songId.isEmpty()) {
            LOGGER.error("[NeteaseMusicAPI] 无法从链接中提取歌曲 ID: " + url);
            return null;
        }

        try {
            SongInfo songInfo = fetchSongInfoInternal(songId);
            if (songInfo != null && songInfo.playUrl != null && !songInfo.playUrl.isEmpty()) {
                // 播放阶段的惰性 /song/url 解析会获取最新直链，导入期不再做可播放性预检。
                LOGGER.info("[NeteaseMusicAPI] 成功获取歌曲信息: " + songInfo.getDisplayName());
                return songInfo;
            }
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 获取歌曲信息失败: " + e.getMessage());
        }

        LOGGER.error("[NeteaseMusicAPI] 获取歌曲信息失败");
        return null;
    }

    /**
     * 异步验证并获取歌曲信息
     */
    public static CompletableFuture<SongInfo> validateAndFetchSongAsync(String url) {
        return CompletableFuture.supplyAsync(() -> validateAndFetchSong(url), IMPORT_EXECUTOR);
    }

    /**
     * 异步解析歌曲 ID 的可播放直链。返回 CompletableFuture<String>，失败时返回 null。
     * 供播放阶段在获取直链后延迟解析最新播放 URL（避免官方外链失效）。
     */
    public static CompletableFuture<String> resolvePlayUrlAsync(String songIdOrUrl) {
        return CompletableFuture.supplyAsync(() -> resolvePlayUrl(songIdOrUrl), IMPORT_EXECUTOR);
    }

    /**
     * 同步解析歌曲 ID 的可播放直链；失败返回 null。
     *
     * <p>按 {@link NeteaseAudioSourceConfig} 当前方案（路径隔离）：
     * <ul>
     *   <li>REMOTE_PUBLIC：仅 自建 NCM 中转，匿名，永不带 Cookie</li>
     *   <li>ACCOUNT_BRIDGE：仅官方直连 eapi（Embedded），Cookie 只打网易，永不走中转</li>
     * </ul>
     * 拿不到直链时回退官方 outer URL（非中转、无 Cookie）。
     */
    public static String resolvePlayUrl(String songIdOrUrl) {
        if (songIdOrUrl == null || songIdOrUrl.isBlank()) {
            return null;
        }
        String raw = songIdOrUrl.trim();
        String songId = raw.matches("^\\d{6,}$") ? raw : extractSongId(raw);
        if (songId == null || songId.isBlank()) {
            return null;
        }
        try {
            String playUrl = resolvePlayUrlByConfiguredMode(songId);
            if (playUrl != null && !playUrl.isBlank()) {
                return playUrl;
            }
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 解析播放直链失败: " + e.getMessage());
        }
        return buildOuterPlayUrl(songId);
    }

    /**
     * 按当前音源方案解析直链（不含 outer 兜底）。
     */
    public static String resolvePlayUrlByConfiguredMode(String songId) {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        if (config.isAccountBridge()) {
            return fetchSongPlayUrlAccountBridge(songId, config);
        }
        return fetchSongPlayUrlRemotePublic(songId);
    }

    /**
     * 异步探测音频时长（毫秒），失败返回 0。
     */
    public static CompletableFuture<Long> probeAudioDurationAsync(String url) {
        return CompletableFuture.supplyAsync(() -> probeAudioDuration(url), IMPORT_EXECUTOR);
    }

    /**
     * 探测音频时长（毫秒），失败返回 0。
     */
    public static long probeAudioDuration(String url) {
        if (url == null || url.isBlank()) {
            return 0L;
        }

        HttpURLConnection connection = null;
        try {
            URL audioUrl = new URL(url.trim());
            connection = (HttpURLConnection) audioUrl.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(SOCKET_TIMEOUT);
            connection.setRequestProperty("User-Agent", NETEASE_USER_AGENT);
            connection.setRequestProperty("Accept", "*/*");
            connection.setRequestProperty("Referer", buildProbeReferer(audioUrl));
            connection.setInstanceFollowRedirects(true);

            int statusCode = connection.getResponseCode();
            if (statusCode == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new DirectLinkExpiredException(statusCode, "HTTP 403 - Forbidden");
            }
            if (statusCode < 200 || statusCode >= 300) {
                return 0L;
            }

            try (InputStream raw = connection.getInputStream();
                    BufferedInputStream buffered = new BufferedInputStream(raw)) {
                AudioFileFormat audioFileFormat = AudioSystem.getAudioFileFormat(buffered);
                long duration = extractDurationMillis(audioFileFormat);
                if (duration > 0) {
                    return duration;
                }
            }

            // 某些直链（尤其是 MP3/VBR 或需要随机访问的解析器）在 InputStream 上无法读出时长，
            // 回退到临时落盘再用 AudioSystem 读取，尽量拿到 duration，避免播放状态机“永不结束”。
            return probeAudioDurationByTempDownload(audioUrl);
        } catch (Exception e) {
            return 0L;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static long probeAudioDurationByTempDownload(URL audioUrl) {
        if (audioUrl == null) {
            return 0L;
        }

        Path tempFile = null;
        HttpURLConnection connection = null;
        try {
            tempFile = Files.createTempFile("miningqwq-audio-probe-", ".bin");

            connection = (HttpURLConnection) audioUrl.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(SOCKET_TIMEOUT);
            connection.setRequestProperty("User-Agent", NETEASE_USER_AGENT);
            connection.setRequestProperty("Accept", "*/*");
            connection.setRequestProperty("Referer", buildProbeReferer(audioUrl));
            connection.setInstanceFollowRedirects(true);

            int statusCode = connection.getResponseCode();
            if (statusCode == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new DirectLinkExpiredException(statusCode, "HTTP 403 - Forbidden");
            }
            if (statusCode < 200 || statusCode >= 300) {
                return 0L;
            }

            // 软上限，避免探测任务在极大文件上长时间卡住。
            final long maxProbeBytes = 80L * 1024L * 1024L; // 80MB
            long written = 0L;

            try (InputStream in = new BufferedInputStream(connection.getInputStream());
                    FileOutputStream out = new FileOutputStream(tempFile.toFile())) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    written += read;
                    if (written >= maxProbeBytes) {
                        break;
                    }
                }
                out.getFD().sync();
            }

            File file = tempFile.toFile();
            if (!file.exists() || file.length() <= 0) {
                return 0L;
            }

            AudioFileFormat audioFileFormat = AudioSystem.getAudioFileFormat(file);
            return extractDurationMillis(audioFileFormat);
        } catch (Exception ignored) {
            return 0L;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * 验证是否为有效的网易云音乐链接
     */
    private static boolean isValidNeteaseUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }

        // 检查 URL 格式
        Matcher matcher = NETEASE_URL_PATTERN.matcher(url);
        if (matcher.matches()) {
            return true;
        }

        // 额外检查：是否包含 music.163.com 域名
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String hostLower = host.toLowerCase();
            return hostLower.contains("music.163.com")
                    || hostLower.equals("163cn.tv")
                    || hostLower.contains("music.126.net");
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * 从输入中提取可用网易云 URL（支持分享文案）
     */
    private static String normalizeToNeteaseUrl(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }

        String trimmed = input.trim();
        if (isValidNeteaseUrl(trimmed)) {
            return trimmed;
        }

        // 常见分享文案里会混入标题和中文文本，这里只提取 URL
        Matcher matcher = URL_IN_TEXT_PATTERN.matcher(trimmed);
        while (matcher.find()) {
            String candidate = matcher.group(1);
            // 去掉句尾标点，避免复制时带入
            candidate = candidate.replaceAll("[)）】】,，。！!？?;；]+$", "");
            if (isValidNeteaseUrl(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 处理 163cn.tv 或 music.163.com 的跳转链接，返回最终 URL
     */
    private static String resolvePossibleRedirect(String url) {
        String current = url;
        for (int i = 0; i < 5; i++) {
            try {
                URI uri = new URI(current);
                String host = uri.getHost();
                if (host == null) {
                    return current;
                }

                String hostLower = host.toLowerCase();
                if (!hostLower.equals("163cn.tv") && !hostLower.contains("music.163.com")) {
                    return current;
                }

                HttpGet request = new HttpGet(current);
                request.setHeader("User-Agent", NETEASE_USER_AGENT);
                request.setHeader("Origin", NETEASE_ORIGIN);
                request.setHeader("Referer", NETEASE_REFERER);
                request.setHeader("Accept", "*/*");

                try (CloseableHttpResponse response = HTTP_CLIENT.execute(request)) {
                    int statusCode = response.getStatusLine().getStatusCode();
                    if (statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307
                            || statusCode == 308) {
                        org.apache.http.Header locationHeader = response.getFirstHeader("Location");
                        if (locationHeader == null) {
                            return current;
                        }
                        String next = locationHeader.getValue();
                        if (next == null || next.isBlank()) {
                            return current;
                        }
                        if (next.startsWith("/")) {
                            next = uri.getScheme() + "://" + host + next;
                        }
                        current = URLDecoder.decode(next, StandardCharsets.UTF_8);
                        continue;
                    }
                    return current;
                }
            } catch (Exception e) {
                return current;
            }
        }
        return current;
    }

    private static String buildProbeReferer(URL requestUrl) {
        if (requestUrl == null) {
            return NETEASE_REFERER;
        }

        String host = requestUrl.getHost();
        if (host == null || host.isBlank()) {
            return NETEASE_REFERER;
        }

        String hostLower = host.toLowerCase();
        if (hostLower.contains("music.163.com") || hostLower.contains("music.126.net")
                || hostLower.equals("163cn.tv")) {
            return NETEASE_REFERER;
        }

        return requestUrl.getProtocol() + "://" + host + "/";
    }

    private static long extractDurationMillis(AudioFileFormat audioFileFormat) {
        if (audioFileFormat == null) {
            return 0L;
        }

        try {
            Object durationProp = audioFileFormat.properties().get("duration");
            long durationFromProp = parseDurationPropertyMillis(durationProp);
            if (durationFromProp > 0) {
                return durationFromProp;
            }
        } catch (Exception ignored) {
        }

        try {
            long frameLength = audioFileFormat.getFrameLength();
            AudioFormat format = audioFileFormat.getFormat();
            if (frameLength > 0 && format != null && format.getFrameRate() > 0) {
                return (long) ((frameLength * 1000.0) / format.getFrameRate());
            }
        } catch (Exception ignored) {
        }

        return 0L;
    }

    private static long parseDurationPropertyMillis(Object durationProp) {
        if (durationProp == null) {
            return 0L;
        }

        long raw;
        try {
            if (durationProp instanceof Long) {
                raw = (Long) durationProp;
            } else if (durationProp instanceof Integer) {
                raw = ((Integer) durationProp).longValue();
            } else if (durationProp instanceof String) {
                raw = Long.parseLong((String) durationProp);
            } else {
                return 0L;
            }
        } catch (Exception e) {
            return 0L;
        }

        if (raw <= 0) {
            return 0L;
        }

        // mp3spi 常见单位是微秒；较小值按毫秒处理。
        if (raw > 5_000_000L) {
            return raw / 1000L;
        }

        return raw;
    }

    /**
     * 从 URL 中提取歌曲 ID
     */
    private static String extractSongId(String url) {
        // 优先解析 query 参数中的 id
        try {
            URI uri = new URI(url);
            String query = uri.getQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    String[] kv = pair.split("=", 2);
                    if (kv.length == 2 && "id".equalsIgnoreCase(kv[0])) {
                        Matcher idInQuery = SONG_ID_PATTERN.matcher(kv[1]);
                        if (idInQuery.find()) {
                            return idInQuery.group();
                        }
                    }
                }
            }

            // #/song?id=xxxx 这类链接中的 id 在 fragment 里
            String fragment = uri.getFragment();
            if (fragment != null && !fragment.isBlank()) {
                int qIndex = fragment.indexOf('?');
                if (qIndex >= 0 && qIndex + 1 < fragment.length()) {
                    String fragmentQuery = fragment.substring(qIndex + 1);
                    for (String pair : fragmentQuery.split("&")) {
                        String[] kv = pair.split("=", 2);
                        if (kv.length == 2 && "id".equalsIgnoreCase(kv[0])) {
                            Matcher idInFragment = SONG_ID_PATTERN.matcher(kv[1]);
                            if (idInFragment.find()) {
                                return idInFragment.group();
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 其次匹配路径中的 song/数字 或 id=数字
        Matcher pathMatcher = Pattern.compile("(?:song/|id=)(\\d+)", Pattern.CASE_INSENSITIVE).matcher(url);
        if (pathMatcher.find()) {
            return pathMatcher.group(1);
        }

        // 最后兜底：提取第一个长度>=6的数字
        Matcher idMatcher = SONG_ID_PATTERN.matcher(url);
        if (idMatcher.find()) {
            String value = idMatcher.group();
            if (value.length() >= 6) {
                return value;
            }
        }

        return null;
    }

    /**
     * 内部方法：获取歌曲信息
     */
    private static SongInfo fetchSongInfoInternal(String songId) {
        // 创建歌曲信息对象
        SongInfo songInfo = new SongInfo();
        songInfo.id = songId;
        // 采用 NetMusic 的官方 outer URL 方案，避免导入阶段因网络校验被误判
        songInfo.playUrl = buildOuterPlayUrl(songId);
        songInfo.name = "网易云歌曲 " + songId;
        songInfo.artist = "未知艺术家";
        songInfo.album = "未知专辑";
        songInfo.duration = 0;

        // 尝试获取更详细的歌曲信息
        try {
            fetchDetailedInfo(songInfo, songId);
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 获取详细信息失败，使用基本信息: " + e.getMessage());
        }

        return songInfo;
    }

    /**
     * 生成官方 outer 播放 URL（作为播放兜底候选 / 导入期 UI 显示的 playUrl）。
     * 这是直接媒体地址，不经过自建 API 服务。
     */
    public static String buildOuterPlayUrl(String songId) {
        return "https://music.163.com/song/media/outer/url?id=" + songId + ".mp3";
    }

    /**
     * 按当前音源查询歌曲详情。
     */
    private static void fetchDetailedInfo(SongInfo songInfo, String songId) throws IOException {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        String responseBody = config.isAccountBridge()
                ? EmbeddedNeteaseClient.fetchSongDetails(List.of(songId), config.getCookie()).toString()
                : fetchRelayMetadata(config.getApiBaseUrl(), "/song/detail?ids=" + songId);

        // 解析 JSON 响应
        try {
            JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();
            if (json.has("songs") && json.get("songs").isJsonArray()) {
                JsonArray songs = json.getAsJsonArray("songs");
                if (songs.size() > 0) {
                    JsonObject song = songs.get(0).getAsJsonObject();

                    if (song.has("name")) {
                        songInfo.name = song.get("name").getAsString();
                    }

                    JsonArray artists = null;
                    if (song.has("artists") && song.get("artists").isJsonArray()) {
                        artists = song.getAsJsonArray("artists");
                    } else if (song.has("ar") && song.get("ar").isJsonArray()) {
                        artists = song.getAsJsonArray("ar");
                    }

                    if (artists != null) {
                        StringBuilder artistNames = new StringBuilder();
                        for (int i = 0; i < artists.size(); i++) {
                            JsonObject artist = artists.get(i).getAsJsonObject();
                            if (artist.has("name")) {
                                if (i > 0)
                                    artistNames.append(", ");
                                artistNames.append(artist.get("name").getAsString());
                            }
                        }
                        if (artistNames.length() > 0) {
                            songInfo.artist = artistNames.toString();
                        }
                    }

                    JsonObject album = null;
                    if (song.has("album") && song.get("album").isJsonObject()) {
                        album = song.get("album").getAsJsonObject();
                    } else if (song.has("al") && song.get("al").isJsonObject()) {
                        album = song.get("al").getAsJsonObject();
                    }

                    if (album != null) {
                        if (album.has("name")) {
                            songInfo.album = album.get("name").getAsString();
                        }
                    }

                    if (song.has("duration")) {
                        songInfo.duration = song.get("duration").getAsLong();
                    } else if (song.has("dt")) {
                        songInfo.duration = song.get("dt").getAsLong();
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 解析歌曲详情失败: " + e.getMessage());
        }
    }

    /** 自定义中转使用匿名标准音质。 */
    private static String fetchSongPlayUrlRemotePublic(String songId) {
        try {
            PlayUrlCandidate candidate = requestSongUrlV1RemoteOnly(requireRelayBaseUrl(), songId);
            return candidate != null ? candidate.url : null;
        } catch (IOException e) {
            LOGGER.debug("[NeteaseMusicAPI] 中转取链失败 id={}: {}", songId, e.getMessage());
            return null;
        }
    }

    static NeteaseAccountGuard.CachedUrl cachedAccountFallback(
            String songId, String quality, boolean rejectTrial) {
        var cached = NeteaseAccountGuard.getCachedUrl(songId, quality);
        return cached != null && cached.trial() && rejectTrial ? null : cached;
    }

    /**
     * 路径 B：官方直连。
     * 仅 EmbeddedNeteaseClient → music.163.com / interface.music.163.com。
     * 永不调用 自建 NCM 中转，失败也不回落中转。
     */
    private static String fetchSongPlayUrlAccountBridge(String songId, NeteaseAudioSourceConfig config) {
        if (config == null) {
            config = NeteaseAudioSourceConfig.get();
        }
        if (!config.hasCookie()) {
            LOGGER.error("[NeteaseMusicAPI] 官方直连路径：未配置 Cookie，返回 null（不回落中转路径）");
            return null;
        }
        if (com.example.audio.netease.NeteaseAccountGuard.isCircuitOpen()) {
            LOGGER.error("[NeteaseMusicAPI] 官方直连熔断中: "
                    + com.example.audio.netease.NeteaseAccountGuard.circuitSummary());
            // 熔断时仍可尝试缓存（按当前首选音质档）
            var cached = cachedAccountFallback(
                    songId, com.example.audio.NeteaseAudioSourceConfig.normalizeQuality(config.getPreferredQuality()), config.isRejectTrialInAccountMode());
            if (cached != null && cached.valid()) {
                if (!cached.trial()) {
                    com.example.network.SharedPlayUrlPacket.share(
                            songId, cached.url(), cached.level(), cached.br());
                }
                return cached.url();
            }
            return null;
        }
        try {
            EmbeddedNeteaseClient.SongUrlResult result = EmbeddedNeteaseClient.resolveSongUrl(
                    songId,
                    config.getPreferredQuality(),
                    config.getCookie(),
                    config.isRejectTrialInAccountMode());
            if (result != null && result.playable()) {
                PlaybackQualityState.setFromLevel(result.level(), result.br());
                LOGGER.info("[NeteaseMusicAPI] 官方直连取链成功: id=" + songId
                        + " level=" + result.level()
                        + " br=" + result.br()
                        + (result.trial() ? " trial" : "")
                        + " cookie=encrypted-session");
                return result.url();
            }
            LOGGER.error("[NeteaseMusicAPI] 官方直连取链失败: id=" + songId);
            return null;
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 官方直连异常: " + e.getMessage());
            return null;
        }
    }

    /**
     * 路径 A 专用：仅请求中转 /song/url/v1（永不附带 Cookie）。
     */
    private static PlayUrlCandidate requestSongUrlV1RemoteOnly(String base, String songId) throws IOException {
        HttpGet request = new HttpGet(base + "/song/url/v1?id=" + songId + "&level=standard&timestamp="
                + System.currentTimeMillis());
        request.setHeader("User-Agent", NETEASE_USER_AGENT);
        request.setHeader("Accept", "application/json,text/plain,*/*");
        request.setHeader("Referer", NETEASE_REFERER);
        try (CloseableHttpResponse response = HTTP_CLIENT.execute(request)) {
            if (response.getStatusLine().getStatusCode() != 200 || response.getEntity() == null) {
                return null;
            }
            return parsePlayUrlCandidateFromBody(EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8));
        }
    }

    private static final class PlayUrlCandidate {
        final String url;
        final boolean trial;
        final String level;
        final int br;

        PlayUrlCandidate(String url, boolean trial, String level, int br) {
            this.url = url;
            this.trial = trial;
            this.level = level;
            this.br = br;
        }
    }

    private static PlayUrlCandidate parsePlayUrlCandidateFromBody(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();
        if (!json.has("data") || !json.get("data").isJsonArray()) {
            return null;
        }
        JsonArray data = json.getAsJsonArray("data");
        if (data.size() == 0) {
            return null;
        }
        JsonElement first = data.get(0);
        if (!first.isJsonObject()) {
            return null;
        }
        JsonObject entry = first.getAsJsonObject();
        if (!entry.has("url") || entry.get("url").isJsonNull()) {
            return null;
        }
        String playUrl = entry.get("url").getAsString();
        if (playUrl == null || playUrl.isBlank()) {
            return null;
        }
        String trimmed = playUrl.trim();
        if (!(trimmed.startsWith("http://") || trimmed.startsWith("https://"))) {
            return null;
        }

        boolean trial = false;
        if (entry.has("freeTrialInfo") && !entry.get("freeTrialInfo").isJsonNull()) {
            JsonElement trialEl = entry.get("freeTrialInfo");
            if (trialEl.isJsonObject()) {
                trial = true;
            } else if (trialEl.isJsonPrimitive()) {
                String asText = trialEl.getAsString();
                trial = asText != null && !asText.isBlank() && !"null".equalsIgnoreCase(asText);
            }
        }

        String level = entry.has("level") && !entry.get("level").isJsonNull()
                ? entry.get("level").getAsString()
                : null;
        int br = 0;
        if (entry.has("br") && !entry.get("br").isJsonNull()) {
            try {
                br = entry.get("br").getAsInt();
            } catch (Exception ignored) {
            }
        }
        return new PlayUrlCandidate(trimmed, trial, level, br);
    }

    /**
     * 从 /playlist/track/all 返回的单曲 JSON 构建 SongInfo（供 NeteasePlaylistClient 复用）。
     * playUrl 置空，由播放阶段惰性解析。
     */
    public static SongInfo songFromTrackJson(JsonObject track) {
        SongInfo song = new SongInfo();
        song.id = track.has("id") && !track.get("id").isJsonNull()
                ? String.valueOf(track.get("id").getAsLong()) : "";
        song.name = readJsonString(track, "name", "网易云歌曲 " + song.id);
        song.artist = joinJsonArrayNames(track, new String[] { "ar", "artists" });
        song.album = "";
        song.albumPic = "";
        if (track.has("al") && track.get("al").isJsonObject()) {
            JsonObject al = track.getAsJsonObject("al");
            song.album = readJsonString(al, "name", "");
            song.albumPic = readJsonString(al, "picUrl", "");
        } else if (track.has("album") && track.get("album").isJsonObject()) {
            JsonObject album = track.getAsJsonObject("album");
            song.album = readJsonString(album, "name", "");
            song.albumPic = readJsonString(album, "picUrl", "");
        }
        song.duration = readJsonDurationMillis(track);
        song.playUrl = "";
        if (song.artist == null || song.artist.isBlank()) {
            song.artist = readJsonString(track, "artist", "未知艺术家");
        }
        if (song.album == null || song.album.isBlank()) {
            song.album = "未知专辑";
        }
        if (song.name == null || song.name.isBlank()) {
            song.name = "网易云歌曲 " + song.id;
        }
        return song;
    }

    /**
     * 从 URL 中提取歌曲 ID（供 AudioPlayer 复用）。
     */
    public static String extractSongIdFromUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        return extractSongId(url);
    }

    private static String readJsonString(JsonObject object, String key, String fallback) {
        if (object == null || key == null || !object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            String value = object.get(key).getAsString();
            return value != null ? value.trim() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String joinJsonArrayNames(JsonObject object, String[] keys) {
        for (String key : keys) {
            if (object == null || !object.has(key) || !object.get(key).isJsonArray()) {
                continue;
            }
            JsonArray array = object.getAsJsonArray(key);
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < array.size(); i++) {
                JsonElement item = array.get(i);
                if (!item.isJsonObject()) {
                    continue;
                }
                String name = readJsonString(item.getAsJsonObject(), "name", "");
                if (!name.isBlank()) {
                    if (names.length() > 0) {
                        names.append(", ");
                    }
                    names.append(name);
                }
            }
            if (names.length() > 0) {
                return names.toString();
            }
        }
        return "";
    }

    private static long readJsonDurationMillis(JsonObject track) {
        if (track == null) {
            return 0L;
        }
        for (String key : new String[] { "dt", "duration" }) {
            if (track.has(key) && !track.get(key).isJsonNull()) {
                try {
                    long raw = track.get(key).getAsLong();
                    if (raw > 0L) {
                        // dt 已是毫秒；极端大值按微秒换算。
                        return raw > 10_000_000L ? raw / 1000L : raw;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return 0L;
    }

    /**
     * 异步搜索歌曲（按当前音源方案，路径隔离）。
     *
     * <ul>
     *   <li>REMOTE_PUBLIC：仅中转 {@code /cloudsearch}（失败回退 {@code /search}），匿名、无 Cookie</li>
     *   <li>ACCOUNT_BRIDGE：仅官方 weapi 直连，Cookie 只打网易，永不走中转</li>
     * </ul>
     */
    public static CompletableFuture<SearchResult> searchSongsAsync(String keywords, int limit, int offset) {
        return CompletableFuture.supplyAsync(() -> searchSongs(keywords, limit, offset), IMPORT_EXECUTOR);
    }

    /**
     * 同步搜索歌曲（按当前音源方案，路径隔离）。
     */
    public static SearchResult searchSongs(String keywords, int limit, int offset) {
        if (keywords == null || keywords.isBlank()) {
            throw new IllegalArgumentException("搜索关键词不能为空");
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 30 : limit, 100));
        int safeOffset = Math.max(0, offset);
        String query = keywords.trim();

        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        if (config.isAccountBridge()) {
            return searchSongsAccountBridge(query, safeLimit, safeOffset, config);
        }
        return searchSongsRemotePublic(query, safeLimit, safeOffset);
    }

    /**
     * 路径 A：远程中转搜索。永不附带 Cookie。
     * 文档：{@code GET /cloudsearch?keywords=} 或 {@code GET /search?keywords=}
     */
    private static SearchResult searchSongsRemotePublic(String keywords, int limit, int offset) {
        Exception lastError = null;
        // cloudsearch 更完整，优先；失败再试 search
        for (String path : new String[] { "cloudsearch", "search" }) {
            try {
                String endpoint = requireRelayBaseUrl() + "/" + path
                        + "?keywords=" + java.net.URLEncoder.encode(keywords, StandardCharsets.UTF_8)
                        + "&type=1"
                        + "&limit=" + limit
                        + "&offset=" + offset
                        + "&timestamp=" + System.currentTimeMillis();

                HttpGet request = new HttpGet(endpoint);
                request.setHeader("User-Agent", NETEASE_USER_AGENT);
                request.setHeader("Accept", "application/json,text/plain,*/*");
                request.setHeader("Referer", NETEASE_REFERER);
                // 隔离：不附加 Cookie

                String responseBody;
                try (CloseableHttpResponse response = HTTP_CLIENT.execute(request)) {
                    int status = response.getStatusLine().getStatusCode();
                    if (status != 200) {
                        throw new IOException("中转搜索 HTTP " + status + " path=/" + path);
                    }
                    if (response.getEntity() == null) {
                        throw new IOException("中转搜索响应为空 path=/" + path);
                    }
                    responseBody = EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
                }

                SearchResult parsed = parseSearchResultJson(responseBody, limit, offset);
                if (parsed != null) {
                    LOGGER.info("[NeteaseMusicAPI] 中转搜索成功: path=/" + path
                            + " q=\"" + keywords + "\" hit=" + parsed.songs.size()
                            + "/" + parsed.totalCount
                            + " via=" + requireRelayBaseUrl());
                    return parsed;
                }
            } catch (Exception e) {
                lastError = e;
                LOGGER.error("[NeteaseMusicAPI] 中转搜索失败 path=/" + path + ": " + e.getMessage());
            }
        }
        if (lastError != null) {
            throw new RuntimeException("中转搜索失败: " + lastError.getMessage(), lastError);
        }
        throw new RuntimeException("中转搜索失败：无结果");
    }

    /**
     * 路径 B：官方直连搜索。永不访问中转。
     */
    private static SearchResult searchSongsAccountBridge(String keywords, int limit, int offset,
            NeteaseAudioSourceConfig config) {
        try {
            String cookie = config != null && config.hasCookie() ? config.getCookie() : null;
            JsonObject result = EmbeddedNeteaseClient.searchSongs(keywords, limit, offset, cookie);
            SearchResult parsed = parseSearchResultObject(result, limit, offset);
            LOGGER.info("[NeteaseMusicAPI] 官方直连搜索成功: q=\"" + keywords + "\" hit="
                    + parsed.songs.size() + "/" + parsed.totalCount
                    + (cookie != null ? " cookie=yes" : " cookie=anon"));
            return parsed;
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 官方直连搜索失败: " + e.getMessage());
            throw new RuntimeException("官方直连搜索失败: " + e.getMessage(), e);
        }
    }

    private static SearchResult parseSearchResultJson(String responseBody, int limit, int offset) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        if (root.has("code") && !root.get("code").isJsonNull()) {
            try {
                int code = root.get("code").getAsInt();
                if (code != 200) {
                    String msg = root.has("msg") && !root.get("msg").isJsonNull()
                            ? root.get("msg").getAsString()
                            : ("code=" + code);
                    throw new IOException("搜索接口返回错误: " + msg);
                }
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            } catch (Exception ignored) {
            }
        }
        if (!root.has("result") || root.get("result").isJsonNull() || !root.get("result").isJsonObject()) {
            // 空结果也算成功
            SearchResult empty = new SearchResult();
            empty.totalCount = 0;
            empty.hasMore = false;
            return empty;
        }
        return parseSearchResultObject(root.getAsJsonObject("result"), limit, offset);
    }

    private static SearchResult parseSearchResultObject(JsonObject result, int limit, int offset) {
        SearchResult out = new SearchResult();
        if (result == null) {
            return out;
        }
        if (result.has("songCount") && !result.get("songCount").isJsonNull()) {
            try {
                out.totalCount = Math.max(0, result.get("songCount").getAsInt());
            } catch (Exception ignored) {
            }
        }
        if (result.has("songs") && result.get("songs").isJsonArray()) {
            JsonArray songs = result.getAsJsonArray("songs");
            for (JsonElement el : songs) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                SongInfo song = songFromTrackJson(el.getAsJsonObject());
                if (song.id != null && !song.id.isBlank()) {
                    // 播放期按当前音源方案惰性取链
                    if (song.playUrl == null || song.playUrl.isBlank()) {
                        song.playUrl = buildOuterPlayUrl(song.id);
                    }
                    out.songs.add(song);
                }
            }
        }
        if (out.totalCount <= 0) {
            out.totalCount = offset + out.songs.size();
        }
        out.hasMore = (offset + out.songs.size()) < out.totalCount
                || out.songs.size() >= Math.max(1, limit);
        // 若本页不足 limit，说明没有更多
        if (out.songs.size() < Math.max(1, limit)) {
            out.hasMore = false;
        }
        return out;
    }

    /**
     * 同步从当前音源获取歌词。
     * 失败时返回空 {@link LyricData}（不抛异常）。
     */
    public static LyricData fetchLyric(String songId, String title, String artist) {
        return fetchLyricBundle(songId, title, artist).data();
    }

    public record LyricBundle(String lrc, String tlyric, LyricData data) {
    }

    public static LyricBundle fetchLyricBundle(String songId, String title, String artist) {
        if (songId == null || songId.isBlank()) {
            return new LyricBundle("", "", LyricData.empty(songId, title, artist));
        }
        String id = songId.trim();
        if (!id.matches("^\\d{6,}$")) {
            String extracted = extractSongId(id);
            if (extracted != null && !extracted.isBlank()) {
                id = extracted;
            }
        }

        String lrc = "";
        String tlyric = "";
        try {
            NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
            String body = config.isAccountBridge()
                    ? EmbeddedNeteaseClient.fetchLyrics(id, config.getCookie()).toString()
                    : fetchRelayMetadata(config.getApiBaseUrl(), "/lyric?id=" + id);
            ParsedLyric raw = parseLyricResponseBody(body);
            lrc = raw.lrc;
            tlyric = raw.tlyric;
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 获取歌词失败 id=" + id + ": " + e.getMessage());
        }

        LyricData data = LyricData.fromLrc(id, title, artist, lrc, tlyric);
        if (!data.isEmpty()) {
            LOGGER.info("[NeteaseMusicAPI] 歌词就绪: id=" + id + " lines=" + data.lines.size()
                    + (data.hasTranslation ? " +tr" : ""));
        }
        return new LyricBundle(lrc, tlyric, data);
    }

    private static String fetchRelayMetadata(String base, String path) throws IOException {
        if (base.isEmpty()) {
            throw new IOException("请先在音源设置中配置中转地址");
        }
        HttpGet request = new HttpGet(base + path);
        request.setHeader("Origin", NETEASE_ORIGIN);
        request.setHeader("Referer", NETEASE_REFERER);
        request.setHeader("User-Agent", NETEASE_USER_AGENT);
        try (CloseableHttpResponse response = HTTP_CLIENT.execute(request)) {
            int status = response.getStatusLine().getStatusCode();
            if (status != 200 || response.getEntity() == null) {
                throw new IOException("中转元数据请求失败，HTTP " + status);
            }
            return EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
        }
    }

    private static final class ParsedLyric {
        final String lrc;
        final String tlyric;

        ParsedLyric(String lrc, String tlyric) {
            this.lrc = lrc != null ? lrc : "";
            this.tlyric = tlyric != null ? tlyric : "";
        }
    }

    /**
     * 兼容 NeteaseCloudMusicApi：
     * <pre>{ "lrc": { "lyric": "..." }, "tlyric": { "lyric": "..." } }</pre>
     * 以及扁平字段 {@code lyric}/{@code tlyric} 字符串。
     */
    private static ParsedLyric parseLyricResponseBody(String body) {
        if (body == null || body.isBlank()) {
            return new ParsedLyric("", "");
        }
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            String lrc = extractLyricField(root, "lrc", "lyric");
            if (lrc.isBlank()) {
                lrc = readJsonString(root, "lyric", "");
            }
            String tlyric = extractLyricField(root, "tlyric", "lyric");
            if (tlyric.isBlank()) {
                tlyric = readJsonString(root, "tlyric", "");
            }
            if (tlyric.isBlank()) {
                tlyric = readJsonString(root, "trans", "");
            }
            return new ParsedLyric(lrc, tlyric);
        } catch (Exception e) {
            LOGGER.error("[NeteaseMusicAPI] 解析歌词 JSON 失败: " + e.getMessage());
            return new ParsedLyric("", "");
        }
    }

    private static String extractLyricField(JsonObject root, String objectKey, String innerKey) {
        if (root == null || !root.has(objectKey) || root.get(objectKey).isJsonNull()) {
            return "";
        }
        JsonElement el = root.get(objectKey);
        if (el.isJsonPrimitive()) {
            try {
                return el.getAsString();
            } catch (Exception e) {
                return "";
            }
        }
        if (el.isJsonObject()) {
            return readJsonString(el.getAsJsonObject(), innerKey, "");
        }
        return "";
    }

    /**
     * 歌曲信息类
     */
    public static class SongInfo {
        public String id;
        public String name;
        public String artist;
        public String album;
        public String albumPic;
        public String playUrl;
        public long duration; // 毫秒

        public String getDisplayName() {
            StringBuilder sb = new StringBuilder();
            if (name != null && !name.isEmpty()) {
                sb.append(name);
            } else {
                sb.append("未知歌曲");
            }
            if (artist != null && !artist.isEmpty()) {
                sb.append(" - ").append(artist);
            }
            return sb.toString();
        }

        @Override
        public String toString() {
            return getDisplayName();
        }
    }

    /**
     * 搜索结果类
     */
    public static class SearchResult {
        public List<SongInfo> songs = new ArrayList<>();
        public int totalCount;
        public boolean hasMore;
    }
}
