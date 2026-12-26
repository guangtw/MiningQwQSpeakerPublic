package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.util.SafeUrlPolicy;
import com.example.audio.netease.EmbeddedNeteaseClient;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按当前音源导入网易歌单，并复用播放链接解析。
 */
public final class NeteasePlaylistClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(NeteasePlaylistClient.class);

    private static final String USER_AGENT = String.join(" ",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
            "AppleWebKit/537.36 (KHTML, like Gecko)",
            "Chrome/124.0.0.0",
            "Safari/537.36");

    private static final Pattern URL_IN_TEXT_PATTERN = Pattern.compile("(https?://[^\\s]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLAYLIST_ID_PATTERN = Pattern.compile("(?:[?&#]id=|/playlist/)(\\d{4,})",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DIGIT_PATTERN = Pattern.compile("\\d{4,}");

    private NeteasePlaylistClient() {
    }

    public record PlaylistMeta(String source, String sourcePlaylistId, String name, String coverImgUrl) {
    }

    public record TrackIssue(String trackId, String trackName, String reason) {
    }

    public record PlaylistImportData(PlaylistMeta meta, List<NeteaseMusicAPI.SongInfo> tracks, List<TrackIssue> issues) {
    }

    public static PlaylistImportData resolvePlaylist(String shareInput) throws IOException {
        String playlistId = extractPlaylistId(shareInput);
        if (playlistId == null || playlistId.isBlank()) {
            throw new IOException("Cannot parse playlist id from input");
        }

        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        boolean direct = config.isAccountBridge();
        String relay = direct ? "" : NeteaseMusicAPI.requireRelayBaseUrl();
        String cookie = direct ? config.getCookie() : "";
        JsonObject detailRoot = direct ? EmbeddedNeteaseClient.fetchPlaylist(playlistId, cookie)
                : fetchJsonObject(relay + "/playlist/detail?id=" + playlistId, true);
        JsonObject playlistObj = null;
        if (detailRoot != null && detailRoot.has("playlist") && detailRoot.get("playlist").isJsonObject()) {
            playlistObj = detailRoot.getAsJsonObject("playlist");
        }
        if (playlistObj == null) {
            throw new IOException("Playlist detail is empty");
        }

        String playlistName = normalizeText(readString(playlistObj, "name"));
        if (playlistName.isBlank()) {
            playlistName = "Netease Playlist " + playlistId;
        }
        String cover = normalizeText(readString(playlistObj, "coverImgUrl"));

        final int pageLimit = 500;
        List<NeteaseMusicAPI.SongInfo> tracks = new ArrayList<>();
        List<TrackIssue> issues = new ArrayList<>();
        if (direct) {
            List<String> ids = playlistTrackIds(playlistObj).stream().limit(1000).toList();
            for (int offset = 0; offset < ids.size(); offset += pageLimit) {
                List<String> pageIds = ids.subList(offset, Math.min(offset + pageLimit, ids.size()));
                JsonArray songs = songsIn(EmbeddedNeteaseClient.fetchSongDetails(pageIds, cookie));
                Map<String, NeteaseMusicAPI.SongInfo> byId = new HashMap<>();
                for (JsonElement element : songs) {
                    if (tracks.size() + issues.size() >= 1000) break;
                    if (element.isJsonObject()) {
                        var song = NeteaseMusicAPI.songFromTrackJson(element.getAsJsonObject());
                        byId.put(song.id, song);
                    }
                }
                for (String id : pageIds) {
                    var song = byId.get(id);
                    if (song == null) {
                        issues.add(new TrackIssue(id, "", "歌曲详情不可用"));
                    } else {
                        tracks.add(song);
                    }
                }
            }
        } else {
            int offset = 0;
            while (offset < 1000) {
                JsonArray songs = songsIn(fetchJsonObject(relay + "/playlist/track/all?id=" + playlistId
                        + "&limit=" + pageLimit + "&offset=" + offset, true));
                for (JsonElement element : songs) {
                    if (tracks.size() + issues.size() >= 1000) break;
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject object = element.getAsJsonObject();
                    String id = normalizeSongId(readString(object, "id"));
                    if (id == null || id.isBlank()) {
                        issues.add(new TrackIssue("", normalizeText(readString(object, "name")), "Missing song id"));
                        continue;
                    }
                    var song = NeteaseMusicAPI.songFromTrackJson(object);
                    song.id = id;
                    tracks.add(song);
                }
                if (songs.size() < pageLimit) {
                    break;
                }
                offset += songs.size();
            }
        }

        PlaylistMeta meta = new PlaylistMeta("netease", playlistId, playlistName, cover);
        return new PlaylistImportData(meta, tracks, issues);
    }

    private static JsonArray songsIn(JsonObject response) {
        return response != null && response.has("songs") && response.get("songs").isJsonArray()
                ? response.getAsJsonArray("songs") : new JsonArray();
    }

    private static List<String> playlistTrackIds(JsonObject playlist) throws IOException {
        if (!playlist.has("trackIds") || !playlist.get("trackIds").isJsonArray()) {
            throw new IOException("网易未返回歌单曲目列表");
        }
        List<String> ids = new ArrayList<>();
        for (JsonElement track : playlist.getAsJsonArray("trackIds")) {
            if (track.isJsonObject()) {
                String id = readString(track.getAsJsonObject(), "id");
                if (id.matches("[0-9]+")) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    public static String refreshSongUrl(String songId) {
        String normalizedId = normalizeSongId(songId);
        if (normalizedId == null || normalizedId.isBlank()) {
            return null;
        }
        try {
            String url = NeteaseMusicAPI.resolvePlayUrlByConfiguredMode(normalizedId);
            if (url != null && !url.isBlank()) {
                return url;
            }
        } catch (Exception e) {
            LOGGER.error("[NeteasePlaylistClient] 刷新播放链接失败: " + MediaDiagnostics.failure(e));
        }
        return null;
    }

    public static String extractPlaylistId(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String trimmed = input.trim();
        if (trimmed.matches("^\\d{4,}$")) {
            return trimmed;
        }

        String directId = tryExtractPlaylistIdFromAnyText(trimmed);
        if (directId != null) {
            return directId;
        }

        String url = extractUrl(trimmed);
        if (url == null) {
            return null;
        }

        String expanded = resolveRedirect(url);
        if (expanded != null) {
            String expandedId = tryExtractPlaylistIdFromAnyText(expanded);
            if (expandedId != null) {
                return expandedId;
            }
        }
        return null;
    }

    private static String tryExtractPlaylistIdFromAnyText(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        Matcher matcher = PLAYLIST_ID_PATTERN.matcher(value);
        if (matcher.find()) {
            return matcher.group(1);
        }

        try {
            URI uri = new URI(value);
            String query = uri.getQuery();
            if (query != null) {
                String idFromQuery = extractIdFromQuery(query);
                if (idFromQuery != null) {
                    return idFromQuery;
                }
            }
            String fragment = uri.getFragment();
            if (fragment != null) {
                String fragmentId = tryExtractPlaylistIdFromAnyText(fragment);
                if (fragmentId != null) {
                    return fragmentId;
                }
            }
        } catch (URISyntaxException ignored) {
        }

        return null;
    }

    private static String extractUrl(String input) {
        Matcher matcher = URL_IN_TEXT_PATTERN.matcher(input);
        if (matcher.find()) {
            return trimTrailingPunctuation(matcher.group(1));
        }
        if (input.startsWith("http://") || input.startsWith("https://")) {
            return trimTrailingPunctuation(input);
        }
        return null;
    }

    private static String trimTrailingPunctuation(String url) {
        if (url == null) {
            return null;
        }
        return url.replaceAll("[)）】》>,，。!！;；]+$", "");
    }

    private static String resolveRedirect(String originalUrl) {
        String current = originalUrl;
        for (int i = 0; i < 4; i++) {
            HttpURLConnection connection = null;
            try {
                if (!SafeUrlPolicy.musicLink(current)) return "";
                SafeUrlPolicy.resolve(current);
                connection = openConnection(current, false);
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        return current;
                    }
                    URL base = new URL(current);
                    current = new URL(base, location).toString();
                    if (!SafeUrlPolicy.musicLink(current)) return "";
                    continue;
                }
                return current;
            } catch (Exception e) {
                return current;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        return current;
    }

    private static String readString(JsonObject object, String key) {
        if (object == null || key == null || !object.has(key)) {
            return "";
        }
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return "";
        }
        try {
            return element.getAsString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String normalizeSongId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        Matcher matcher = DIGIT_PATTERN.matcher(trimmed);
        return matcher.find() ? matcher.group() : trimmed;
    }

    private static String extractIdFromQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && "id".equalsIgnoreCase(kv[0])) {
                Matcher matcher = DIGIT_PATTERN.matcher(kv[1]);
                if (matcher.find()) {
                    return matcher.group();
                }
            }
        }
        return null;
    }

    private static JsonObject fetchJsonObject(String url, boolean followRedirects) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = openConnection(url, followRedirects);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status + " for " + url);
            }
            String content = readBodyAsUtf8(connection);
            if (content == null || content.isBlank()) {
                return null;
            }
            JsonElement element = JsonParser.parseString(content);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static HttpURLConnection openConnection(String url, boolean followRedirects) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(25_000);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Accept", "application/json,text/plain,*/*");
        connection.setInstanceFollowRedirects(false);
        return connection;
    }

    private static String readBodyAsUtf8(HttpURLConnection connection) throws IOException {
        InputStream stream;
        try {
            stream = connection.getInputStream();
        } catch (IOException ex) {
            stream = connection.getErrorStream();
        }
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            byte[] bytes = SafeUrlPolicy.read(in, 4 * 1024 * 1024);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }


    public static String normalizeText(String value) {
        if (value == null) {
            return "";
        }
        String text = value;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        text = text.replace('\u0000', ' ');
        text = text.replaceAll("[\\p{Cntrl}&&[^\n\t\r]]", "");
        text = text.trim();
        return text;
    }
}
