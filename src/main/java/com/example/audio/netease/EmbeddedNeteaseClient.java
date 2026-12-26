package com.example.audio.netease;

import com.example.MiningQwQMod;
import com.example.audio.NeteasePlaybackPolicy;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网易账号直连客户端：模组内 weapi/eapi 加密，直打网易域名。
 * <p>
 * <b>隔离约束：</b>本类绝不访问 兼容 API 中转；Cookie 只发往 music.163.com /
 * interface.music.163.com。
 */
public final class EmbeddedNeteaseClient {
    private static final String WEAPI_BASE = "https://music.163.com";
    private static final String EAPI_BASE = "https://interface.music.163.com";
    /**
     * 统一设备画像：扫码/搜索/取链共用同一 PC 客户端 UA，降低「多端分裂」风控特征。
     */
    private static final String CLIENT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String WEAPI_UA = CLIENT_UA;
    /**
     * eapi 取链专用 UA：模拟网易云 iOS 客户端（与 Mineradio-Bridge 一致）。
     * 服务端据 UA + Cookie 客户端字段识别客户端会话——SVIP 的 Hi-Res/母带
     * 仅对客户端会话开放，Chrome UA 会被按网页会话处理而降级到无损。
     */
    private static final String EAPI_UA =
            "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)";
    /**
     * eapi sky/全景声专用 UA：与 PC 端 cookie（os=pc）保持一致，
     * 避免「UA 说 iPhone、cookie 说 Windows」的特征矛盾触发风控。
     */
    private static final String EAPI_UA_PC =
            "NeteaseMusic 3.0.16 (Windows 10; x64; zh_CN)";
    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 18_000;

    private EmbeddedNeteaseClient() {
    }

    public record SongUrlResult(String url, String level, int br, boolean trial) {
        public boolean playable() {
            return url != null && !url.isBlank();
        }
    }

    public record QrKeyResult(String unikey, String qrUrl, byte[] pngBytes) {
    }

    public record QrPollResult(int code, String message, String cookieHeader) {
        public boolean success() {
            return code == 803 && cookieHeader != null && cookieHeader.toUpperCase(Locale.ROOT).contains("MUSIC_U");
        }
    }

    // ---------------- Song URL (eapi, Mineradio-compatible ladder) ----------------

    /** 会话级失败档位记忆：服务端按会话统一降级，连续失败后跳过该档，降低请求频率与风控暴露。 */
    private static final Map<String, Integer> LEVEL_FAIL_COUNT = new ConcurrentHashMap<>();
    private static final Map<String, Long> LEVEL_FAILED = new ConcurrentHashMap<>();

    public static void resetQualityFailures() {
        LEVEL_FAILED.clear();
        LEVEL_FAIL_COUNT.clear();
    }

    private static void markLevelFailed(String level) {
        if (level == null || level.isBlank()) {
            return;
        }
        int count = LEVEL_FAIL_COUNT.merge(level, 1, Integer::sum);
        if (count >= 2) {
            LEVEL_FAILED.put(level, System.currentTimeMillis() + 60_000L);
            LEVEL_FAIL_COUNT.remove(level);
            MiningQwQMod.LOGGER.info("[EmbeddedNetease] 档位 " + level + " 连续失败，暂缓一分钟（降请求频率）");
        }
    }

    private static void markLevelOk(String level) {
        if (level == null) {
            return;
        }
        LEVEL_FAILED.remove(level);
        LEVEL_FAIL_COUNT.remove(level);
    }

    public static SongUrlResult resolveSongUrl(String songId, String preferredLevel, String cookieHeader,
            boolean rejectTrial) {
        long account=NeteaseAccountGuard.generation();
        // The caller may have captured its settings before this worker was
        // scheduled. A stale header must not acquire a newer cache generation.
        if (songId == null || !songId.matches("[0-9]{1,64}")
                || !com.example.audio.NeteaseAudioSourceConfig.matchesAccount(account,cookieHeader)) {
            return new SongUrlResult(null, null, 0, false);
        }
        String id = songId.trim();

        // 熔断/冷却检查（循环内每档仍可命中缓存，不发新请求）
        String blocked = NeteaseAccountGuard.checkResolveAllowed(id);

        List<String> ladder = qualityLadder(preferredLevel);
        // 收敛阶梯：最多尝试 MAX_QUALITY_ATTEMPTS 档，降低连打
        if (ladder.size() > NeteaseAccountGuard.MAX_QUALITY_ATTEMPTS) {
            ladder = new ArrayList<>(ladder.subList(0, NeteaseAccountGuard.MAX_QUALITY_ATTEMPTS));
            ladder.set(ladder.size() - 1, "standard");
        }
        SongUrlResult trialFallback = null;
        boolean attempted = false;
        for (String level : ladder) {
            if (account!=NeteaseAccountGuard.generation()) return new SongUrlResult(null,null,0,false);
            // 0) 本会话已确认失败的档位直接跳过（服务端按会话统一降级）
            if (!"standard".equals(level) && LEVEL_FAILED.getOrDefault(level, 0L) > System.currentTimeMillis()) {
                continue;
            }
            // 1) 该档缓存（切档后不命中旧档直链；缓存命中时同步刷新展示音质）
            NeteaseAccountGuard.CachedUrl cached = NeteaseAccountGuard.getCachedUrl(id, level);
            if (cached != null && cached.valid()) {
                if (cached.trial() && rejectTrial) {
                    if (trialFallback == null) {
                        trialFallback = new SongUrlResult(cached.url(), cached.level(), cached.br(), cached.trial());
                    }
                    continue;
                }
                com.example.audio.PlaybackQualityState.setFromLevel(cached.level(), cached.br());
                if (!cached.trial()) {
                    com.example.network.SharedPlayUrlPacket.share(
                            id, cached.url(), cached.level(), cached.br());
                }
                return new SongUrlResult(cached.url(), cached.level(), cached.br(), cached.trial());
            }
            // 2) 熔断/冷却中：不发新请求，继续看下一档缓存
            if (blocked != null) {
                continue;
            }
            // 3) 请求该档
            try {
                if (!attempted) {
                    NeteaseAccountGuard.markResolved(id);
                    attempted = true;
                }
                SongUrlResult one = requestSongUrlOnce(id, level, cookieHeader);
                if (account!=NeteaseAccountGuard.generation()) return new SongUrlResult(null,null,0,false);
                if (one == null || !one.playable()) {
                    markLevelFailed(level);
                    continue;
                }
                if (one.trial() && rejectTrial) {
                    if (trialFallback == null) {
                        trialFallback = one;
                    }
                    continue;
                }
                markLevelOk(level);
                NeteaseAccountGuard.cacheIfCurrent(account,id,one.url(),one.level(),one.br(),one.trial());
                com.example.audio.PlaybackQualityState.setFromLevel(one.level(), one.br());
                // Only a current, explicitly volunteered lookup can publish the result.
                if (!one.trial()) {
                    com.example.network.SharedPlayUrlPacket.share(id, one.url(), one.level(), one.br());
                }
                return one;
            } catch (AuthFailureException e) {
                if (account!=NeteaseAccountGuard.generation()) return new SongUrlResult(null,null,0,false);
                NeteaseAccountGuard.tripIfCurrent(account);
                return new SongUrlResult(null, null, 0, false);
            } catch (Exception e) {
                if (account!=NeteaseAccountGuard.generation()) return new SongUrlResult(null,null,0,false);
                markLevelFailed(level);
                MiningQwQMod.LOGGER.debug("[EmbeddedNetease] lookup failed ({})", e.getClass().getSimpleName());
            }
        }
        NeteasePlaybackPolicy playbackPolicy = NeteasePlaybackPolicy.forConfig(true, true, rejectTrial);
        if (trialFallback != null && trialFallback.playable() && playbackPolicy.acceptTrialResult()) {
            NeteaseAccountGuard.cacheIfCurrent(account,id, trialFallback.url(), trialFallback.level(),
                    trialFallback.br(), trialFallback.trial());
            return trialFallback;
        }
        return new SongUrlResult(null, null, 0, false);
    }

    private static final class AuthFailureException extends Exception {
        AuthFailureException(String message) {
            super(message);
        }
    }

    private static SongUrlResult requestSongUrlOnce(String songId, String level, String cookieHeader) throws Exception {
        JsonObject body = new JsonObject();
        // eapi v1 使用 ids JSON 数组字符串
        body.addProperty("ids", "[" + songId + "]");
        body.addProperty("level", level != null ? level : "standard");
        // encodeType 统一 flac（社区实现 sky 档同样用 flac——全景声直链由服务端决定封装）
        body.addProperty("encodeType", "flac");
        // 沉浸环绕声（sky）需指定环绕类型；c51 为社区默认
        boolean sky = "sky".equals(level);
        if (sky) {
            body.addProperty("immerseType", "c51");
        }
        body.addProperty("csrf_token", extractCookieValue(cookieHeader, "__csrf"));

        // sky/全景声：杜比与沉浸环绕需 PC 端 cookie（os=pc）才返回正常码率
        HttpResult raw = sky
                ? eapiRawPc("/api/song/enhance/player/url/v1", body, cookieHeader)
                : eapiRaw("/api/song/enhance/player/url/v1", body, cookieHeader);
        throwIfAuthFailure(raw);
        JsonObject root = raw.json();
        if (root != null && root.has("data") && root.get("data").isJsonArray()) {
            JsonArray data = root.getAsJsonArray("data");
            if (!data.isEmpty() && data.get(0).isJsonObject()) {
                SongUrlResult r = parseUrlEntry(data.get(0).getAsJsonObject(), level);
                if (r != null && r.playable()) {
                    // 服务端静默降级（请求 sky/hires 返回 lossless）：服务端按会话统一降级，
                    // 继续尝试更高档无意义——直接接受降级结果并标记该档失败（下次跳过），
                    // 显著降低请求频率与风控暴露
                    if (r.level() != null && !r.level().equalsIgnoreCase(level)) {
                        MiningQwQMod.LOGGER.info("[EmbeddedNetease] eapi v1 level=" + level
                                + " 实际返回 " + r.level() + " (br=" + r.br() + ")——被服务端降级，直接采用");
                        markLevelFailed(level);
                        return r;
                    }
                    return r;
                }
                // 诊断：eapi v1 返回了 data 但无可用直链（多为该档无权限/曲目不支持）
                MiningQwQMod.LOGGER.info("[EmbeddedNetease] eapi v1 level=" + level + " 无直链: "
                        + summarizeJson(root));
            }
        } else {
            MiningQwQMod.LOGGER.info("[EmbeddedNetease] eapi v1 level=" + level + " 响应异常: "
                    + (root != null ? summarizeJson(root) : "null"));
        }

        // 回退 1：旧 br 接口
        SongUrlResult legacy = requestSongUrlLegacy(songId, level, cookieHeader);
        if (legacy != null && legacy.playable()) {
            return legacy;
        }
        // 回退 2：weapi v1（web 会话配 web 接口，部分账号/曲目经此可拿 hires）
        return requestSongUrlWeapi(songId, level, cookieHeader);
    }

    /**
     * weapi v1 取链（web 会话的「正统」接口）：部分账号/曲目经 eapi 拿不到 hires，
     * 但 weapi（浏览器 UA + web Cookie）可以返回。作为 eapi 失败后的最后回退。
     */
    private static SongUrlResult requestSongUrlWeapi(String songId, String level, String cookieHeader) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("ids", "[" + songId + "]");
        body.addProperty("level", level != null ? level : "standard");
        body.addProperty("encodeType", "sky".equals(level) ? "mp4" : "flac");
        body.addProperty("csrf_token", extractCookieValue(cookieHeader, "__csrf"));
        HttpResult raw = weapiRaw("song/enhance/player/url/v1", body, cookieHeader);
        throwIfAuthFailure(raw);
        JsonObject root = raw.json();
        if (root == null || !root.has("data") || !root.get("data").isJsonArray()) {
            return null;
        }
        JsonArray data = root.getAsJsonArray("data");
        if (data.isEmpty() || !data.get(0).isJsonObject()) {
            return null;
        }
        SongUrlResult r = parseUrlEntry(data.get(0).getAsJsonObject(), level);
        if (r == null) {
            MiningQwQMod.LOGGER.info("[EmbeddedNetease] weapi v1 level=" + level + " 无直链: "
                    + summarizeJson(root));
        }
        return r;
    }

    private static SongUrlResult requestSongUrlLegacy(String songId, String level, String cookieHeader) throws Exception {
        int br = switch (level == null ? "" : level) {
            // 臻品全景声（空间音频）与 Hi-Res 均以高码率标记请求
            case "sky" -> 1999000;
            case "jymaster" -> 999000;
            // Hi-Res 的 br 标记为 1999000（24bit 高解析），与 Mineradio 一致
            case "hires" -> 1999000;
            case "lossless" -> 999000;
            case "exhigh" -> 320000;
            default -> 128000;
        };
        JsonObject body = new JsonObject();
        body.addProperty("ids", "[" + songId + "]");
        body.addProperty("br", br);
        body.addProperty("csrf_token", extractCookieValue(cookieHeader, "__csrf"));
        HttpResult raw = eapiRaw("/api/song/enhance/player/url", body, cookieHeader);
        throwIfAuthFailure(raw);
        JsonObject root = raw.json();
        if (root == null || !root.has("data") || !root.get("data").isJsonArray()) {
            return null;
        }
        JsonArray data = root.getAsJsonArray("data");
        if (data.isEmpty() || !data.get(0).isJsonObject()) {
            return null;
        }
        return parseUrlEntry(data.get(0).getAsJsonObject(), level);
    }

    private static void throwIfAuthFailure(HttpResult raw) throws AuthFailureException {
        if (raw == null) {
            return;
        }
        String bodySnippet = raw.json() != null ? raw.json().toString() : "";
        if (NeteaseAccountGuard.looksLikeAuthFailure(raw.status(), bodySnippet)) {
            throw new AuthFailureException("HTTP " + raw.status());
        }
        // 业务码 301 未登录
        if (raw.json() != null && raw.json().has("code") && !raw.json().get("code").isJsonNull()) {
            try {
                int code = raw.json().get("code").getAsInt();
                if (code == 301 || code == 302 || code == 401 || code == 403) {
                    throw new AuthFailureException("业务码 " + code);
                }
            } catch (AuthFailureException e) {
                throw e;
            } catch (Exception ignored) {
            }
        }
    }

    private static SongUrlResult parseUrlEntry(JsonObject entry, String requestedLevel) {
        if (entry == null || !entry.has("url") || entry.get("url").isJsonNull()) {
            return null;
        }
        String url = entry.get("url").getAsString();
        if (url == null || url.isBlank()) {
            return null;
        }
        boolean trial = false;
        if (entry.has("freeTrialInfo") && !entry.get("freeTrialInfo").isJsonNull()) {
            JsonElement t = entry.get("freeTrialInfo");
            if (t.isJsonObject()) {
                trial = true;
            } else if (t.isJsonPrimitive()) {
                String s = t.getAsString();
                trial = s != null && !s.isBlank() && !"null".equalsIgnoreCase(s);
            }
        }
        String level = entry.has("level") && !entry.get("level").isJsonNull()
                ? entry.get("level").getAsString()
                : requestedLevel;
        int br = 0;
        try {
            if (entry.has("br") && !entry.get("br").isJsonNull()) {
                br = entry.get("br").getAsInt();
            }
        } catch (Exception ignored) {
        }
        return new SongUrlResult(url.trim(), level, br, trial);
    }

    private static List<String> qualityLadder(String preferred) {
        String pref = preferred == null ? "hires" : preferred.toLowerCase(Locale.ROOT);
        String[] order = {"sky", "jymaster", "hires", "lossless", "exhigh", "standard"};
        int start = 2; // default hires
        for (int i = 0; i < order.length; i++) {
            if (order[i].equals(pref)) {
                start = i;
                break;
            }
        }
        List<String> out = new ArrayList<>();
        for (int i = start; i < order.length; i++) {
            out.add(order[i]);
        }
        return out;
    }

    /**
     * 拉取登录用户资料（官方直连，仅 Cookie 打网易）。
     * 尝试 /api/nuser/account/get 与 login/status。
     */
    public static JsonObject fetchAccountProfile(String cookieHeader) throws Exception {
        Exception last = null;
        Map<String, String> form = new LinkedHashMap<>();
        form.put("csrf_token", extractCookieValue(cookieHeader, "__csrf"));
        for (String path : new String[] {
                "/api/nuser/account/get",
                "/api/w/nuser/account/get",
                "/api/login/status"
        }) {
            try {
                for (String base : new String[] { WEAPI_BASE, EAPI_BASE }) {
                    HttpResult r = postForm(base + path, form, WEAPI_UA, WEAPI_BASE + "/",
                            buildBrowserCookieHeader(cookieHeader), false);
                    if (r.json() != null) {
                        int code = r.json().has("code") ? r.json().get("code").getAsInt() : 200;
                        if (code == 200 || r.json().has("profile") || r.json().has("account")) {
                            return r.json();
                        }
                    }
                }
            } catch (Exception e) {
                last = e;
            }
        }
        // weapi 回退
        try {
            JsonObject body = new JsonObject();
            body.addProperty("csrf_token", extractCookieValue(cookieHeader, "__csrf"));
            JsonObject root = weapiJson("w/nuser/account/get", body, cookieHeader);
            if (root != null) {
                return root;
            }
        } catch (Exception e) {
            last = e;
        }
        if (last != null) {
            throw last;
        }
        throw new IllegalStateException("无法获取账号资料");
    }

    // ---------------- Search (official /api only, never relay) ----------------

    /**
     * 官方直连搜索（路径 B）。只访问 music.163.com / interface.music.163.com，
     * 绝不经 自建中转。
     *
     * <p>优先明文 {@code POST /api/cloudsearch/pc}（实测比 weapi 更稳定）；
     * 再回退 weapi。
     *
     * @param keywords 关键词
     * @param limit    条数（默认 30，上限 100）
     * @param offset   分页偏移
     * @param cookieHeader 可选 Cookie；搜索可不登录，有 Cookie 时结果更完整
     * @return 原始 result 节点（含 songs / songCount），失败抛异常
     */
    public static JsonObject searchSongs(String keywords, int limit, int offset, String cookieHeader)
            throws Exception {
        if (keywords == null || keywords.isBlank()) {
            throw new IllegalArgumentException("搜索关键词不能为空");
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 30 : limit, 100));
        int safeOffset = Math.max(0, offset);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("s", keywords.trim());
        form.put("type", "1");
        form.put("limit", String.valueOf(safeLimit));
        form.put("offset", String.valueOf(safeOffset));
        form.put("total", "true");

        Exception lastError = null;

        // 1) 明文 /api/cloudsearch/pc（最稳）
        for (String base : new String[] { WEAPI_BASE, EAPI_BASE }) {
            try {
                String url = base + "/api/cloudsearch/pc";
                HttpResult result = postForm(url, form, WEAPI_UA, WEAPI_BASE + "/",
                        buildBrowserCookieHeader(cookieHeader), false);
                JsonObject root = result.json();
                JsonObject parsed = extractSearchResult(root);
                if (parsed != null) {
                    return parsed;
                }
                if (root != null) {
                    lastError = new IllegalStateException("官方搜索无 songs: " + summarizeJson(root));
                }
            } catch (Exception e) {
                lastError = e;
                MiningQwQMod.LOGGER.debug("[EmbeddedNetease] api cloudsearch via {} failed: {}",
                        base, e.getMessage());
            }
        }

        // 2) weapi 回退
        JsonObject body = new JsonObject();
        body.addProperty("s", keywords.trim());
        body.addProperty("type", 1);
        body.addProperty("limit", safeLimit);
        body.addProperty("offset", safeOffset);
        body.addProperty("total", true);
        body.addProperty("csrf_token", extractCookieValue(cookieHeader, "__csrf"));
        try {
            JsonObject root = weapiJson("cloudsearch/get/web", body, cookieHeader);
            JsonObject parsed = extractSearchResult(root);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception e) {
            lastError = e;
            MiningQwQMod.LOGGER.debug("[EmbeddedNetease] weapi cloudsearch failed: {}", e.getMessage());
        }

        if (lastError != null) {
            throw lastError;
        }
        throw new IllegalStateException("官方搜索无有效结果");
    }

    private static JsonObject extractSearchResult(JsonObject root) {
        if (root == null) {
            return null;
        }
        if (root.has("result") && root.get("result").isJsonObject()) {
            JsonObject result = root.getAsJsonObject("result");
            if (result.has("songs") || result.has("songCount")) {
                return result;
            }
        }
        // 部分接口直接返回 songs
        if (root.has("songs") && root.get("songs").isJsonArray()) {
            return root;
        }
        return null;
    }

    // ---------------- QR login (official /api, never relay) ----------------

    /**
     * 创建扫码会话。优先明文 {@code POST /api/login/qrcode/unikey}（weapi 在部分网络会空响应）。
     */
    public static QrKeyResult createQrSession() throws Exception {
        Exception lastError = null;
        for (String base : new String[] { WEAPI_BASE, EAPI_BASE }) {
            try {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("type", "1");
                String url = base + "/api/login/qrcode/unikey";
                HttpResult result = postForm(url, form, WEAPI_UA, WEAPI_BASE + "/",
                        buildBrowserCookieHeader(null), true);
                JsonObject root = result.json();
                String unikey = extractUnikey(root);
                if (unikey != null && !unikey.isBlank()) {
                    String qrUrl = "https://music.163.com/login?codekey=" + unikey;
                    byte[] png = renderQrPng(qrUrl, 320);
                    MiningQwQMod.LOGGER.info("[EmbeddedNetease] QR unikey ok via {}/api", base);
                    return new QrKeyResult(unikey, qrUrl, png);
                }
                lastError = new IllegalStateException("官方接口未返回二维码 key: " + summarizeJson(root)
                        + (result.status() > 0 ? " HTTP " + result.status() : ""));
            } catch (Exception e) {
                lastError = e;
                MiningQwQMod.LOGGER.debug("[EmbeddedNetease] QR unikey via {} failed: {}", base, e.getMessage());
            }
        }

        // weapi 回退（少数环境仍可用）
        try {
            JsonObject body = new JsonObject();
            body.addProperty("type", 1);
            JsonObject root = weapiJson("login/qrcode/unikey", body, null);
            String unikey = extractUnikey(root);
            if (unikey != null && !unikey.isBlank()) {
                String qrUrl = "https://music.163.com/login?codekey=" + unikey;
                byte[] png = renderQrPng(qrUrl, 320);
                return new QrKeyResult(unikey, qrUrl, png);
            }
            lastError = new IllegalStateException("weapi 未返回二维码 key: " + summarizeJson(root));
        } catch (Exception e) {
            lastError = e;
        }

        throw new IllegalStateException("官方扫码会话创建失败: "
                + (lastError != null ? lastError.getMessage() : "unknown"), lastError);
    }

    private static String extractUnikey(JsonObject root) {
        if (root == null) {
            return null;
        }
        if (root.has("unikey") && !root.get("unikey").isJsonNull()) {
            return root.get("unikey").getAsString();
        }
        if (root.has("data") && root.get("data").isJsonObject()) {
            JsonObject data = root.getAsJsonObject("data");
            if (data.has("unikey") && !data.get("unikey").isJsonNull()) {
                return data.get("unikey").getAsString();
            }
        }
        return null;
    }

    public static QrPollResult pollQrLogin(String unikey) throws Exception {
        if (unikey == null || unikey.isBlank()) {
            return new QrPollResult(-1, "缺少 key", null);
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("key", unikey);
        form.put("type", "1");

        Exception lastError = null;
        for (String base : new String[] { WEAPI_BASE, EAPI_BASE }) {
            try {
                String url = base + "/api/login/qrcode/client/login";
                HttpResult result = postForm(url, form, WEAPI_UA, WEAPI_BASE + "/",
                        buildBrowserCookieHeader(null), true);
                JsonObject root = result.json();
                if (root == null) {
                    lastError = new IllegalStateException("扫码检查空响应 via " + base);
                    continue;
                }
                int code = root.has("code") && !root.get("code").isJsonNull()
                        ? root.get("code").getAsInt() : -1;
                String message = root.has("message") && !root.get("message").isJsonNull()
                        ? root.get("message").getAsString()
                        : switch (code) {
                            case 801 -> "等待扫码";
                            case 802 -> "已扫码，请在手机确认";
                            case 803 -> "登录成功";
                            case 800 -> "二维码过期";
                            default -> "状态 " + code;
                        };
                String cookie = null;
                if (code == 803) {
                    cookie = mergeCookies(result.setCookies(), extractCookieFromBody(root));
                    if (cookie == null || !cookie.toUpperCase(Locale.ROOT).contains("MUSIC_U")) {
                        cookie = result.setCookies();
                    }
                    cookie = normalizeCookieHeader(cookie);
                    // 累积 NMTID 等辅助 cookie，提高后续 eapi 取链成功率
                    cookie = mergeCookies(buildBrowserCookieHeader(null), cookie);
                    cookie = normalizeCookieHeader(cookie);
                }
                return new QrPollResult(code, message, cookie);
            } catch (Exception e) {
                lastError = e;
                MiningQwQMod.LOGGER.debug("[EmbeddedNetease] QR poll via {} failed: {}", base, e.getMessage());
            }
        }

        // weapi 回退
        try {
            JsonObject body = new JsonObject();
            body.addProperty("key", unikey);
            body.addProperty("type", 1);
            HttpResult result = weapiRaw("login/qrcode/client/login", body, null);
            JsonObject root = result.json();
            int code = root != null && root.has("code") ? root.get("code").getAsInt() : -1;
            String message = root != null && root.has("message") && !root.get("message").isJsonNull()
                    ? root.get("message").getAsString()
                    : "状态 " + code;
            String cookie = null;
            if (code == 803) {
                cookie = normalizeCookieHeader(
                        mergeCookies(result.setCookies(), extractCookieFromBody(root)));
            }
            return new QrPollResult(code, message, cookie);
        } catch (Exception e) {
            lastError = e;
        }

        return new QrPollResult(-1,
                lastError != null ? lastError.getMessage() : "扫码检查失败", null);
    }

    private static String summarizeJson(JsonObject root) {
        if (root == null) {
            return "null";
        }
        try {
            String s = root.toString();
            return s.length() > 160 ? s.substring(0, 160) + "…" : s;
        } catch (Exception e) {
            return root.getClass().getSimpleName();
        }
    }

    /**
     * 浏览器风格基础 Cookie；合并用户 Cookie。扫码/搜索匿名调用也需要 os/appver 等字段。
     */
    private static String buildBrowserCookieHeader(String userCookie) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("os", "pc");
        map.put("appver", "2.9.7");
        map.put("osver", "Microsoft-Windows-10-Professional-build-19045-64bit");
        map.put("channel", "netease");
        putCookies(map, userCookie);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() == null || e.getValue().isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    // ---------------- HTTP weapi / eapi ----------------

    private static HttpResult eapiRaw(String apiPath, JsonObject data, String cookieHeader) throws Exception {
        return eapiRawInternal(apiPath, data, buildEapiCookieHeader(cookieHeader));
    }

    /** sky/全景声专用：PC 端 cookie（os=pc）+ PC 端 UA，特征一致。 */
    private static HttpResult eapiRawPc(String apiPath, JsonObject data, String cookieHeader) throws Exception {
        String uri = apiPath.startsWith("/api/") ? apiPath : "/api/" + apiPath.replaceFirst("^/+", "");
        String json = data != null ? data.toString() : "{}";
        Map<String, String> enc = NeteaseCrypto.eapiEncrypt(uri, json);
        String pathSuffix = uri.startsWith("/api/") ? uri.substring(5) : uri;
        String url = EAPI_BASE + "/eapi/" + pathSuffix;
        return postForm(url, enc, EAPI_UA_PC, null, buildEapiCookieHeaderPc(cookieHeader), true);
    }

    private static HttpResult eapiRawInternal(String apiPath, JsonObject data, String eapiCookie) throws Exception {
        String uri = apiPath.startsWith("/api/") ? apiPath : "/api/" + apiPath.replaceFirst("^/+", "");
        String json = data != null ? data.toString() : "{}";
        Map<String, String> enc = NeteaseCrypto.eapiEncrypt(uri, json);
        String pathSuffix = uri.startsWith("/api/") ? uri.substring(5) : uri;
        String url = EAPI_BASE + "/eapi/" + pathSuffix;
        // eapi 走 interface 域名，UA/Cookie 模拟客户端；不带网页 Referer/Origin
        return postForm(url, enc, EAPI_UA, null, eapiCookie, true);
    }

    public static JsonObject fetchSongDetails(List<String> songIds, String cookie) throws IOException {
        JsonArray ids = new JsonArray();
        for (String id : songIds) {
            if (id == null || !id.matches("[0-9]+")) {
                throw new IOException("无效的网易歌曲 ID");
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("id", id);
            ids.add(entry);
        }
        JsonObject data = new JsonObject();
        data.addProperty("c", ids.toString());
        return readMetadata("v3/song/detail", data, cookie);
    }

    public static JsonObject fetchPlaylist(String id, String cookie) throws IOException {
        JsonObject data = new JsonObject();
        data.addProperty("id", id);
        data.addProperty("n", 0);
        data.addProperty("s", 0);
        return readMetadata("v6/playlist/detail", data, cookie);
    }

    public static JsonObject fetchLyrics(String id, String cookie) throws IOException {
        JsonObject data = new JsonObject();
        data.addProperty("id", id);
        data.addProperty("lv", -1);
        data.addProperty("tv", -1);
        return readMetadata("song/lyric", data, cookie);
    }

    private static JsonObject readMetadata(String path, JsonObject data, String cookie) throws IOException {
        try {
            HttpResult result = weapiRaw(path, data, buildBrowserCookieHeader(cookie));
            if (result.status() == 200 && result.json() != null) {
                return result.json();
            }
            throw new IOException("网易元数据请求失败，HTTP " + result.status());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("网易元数据请求失败", e);
        }
    }

    private static JsonObject weapiJson(String path, JsonObject data, String cookieHeader) throws Exception {
        return weapiRaw(path, data, cookieHeader).json();
    }

    private static HttpResult weapiRaw(String path, JsonObject data, String cookieHeader) throws Exception {
        String apiPath = path.replaceFirst("^/+", "").replaceFirst("^weapi/", "").replaceFirst("^api/", "");
        String json = data != null ? data.toString() : "{}";
        Map<String, String> enc = NeteaseCrypto.weapiEncrypt(json);
        String url = WEAPI_BASE + "/weapi/" + apiPath;
        return postForm(url, enc, WEAPI_UA, WEAPI_BASE + "/", cookieHeader, true);
    }

    private static HttpResult postForm(String url, Map<String, String> form, String userAgent, String referer,
            String cookieHeader, boolean collectSetCookie) throws Exception {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8));
            body.append('=');
            body.append(URLEncoder.encode(e.getValue() != null ? e.getValue() : "", StandardCharsets.UTF_8));
        }
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("Accept", "*/*");
            if (referer != null) {
                conn.setRequestProperty("Referer", referer);
                conn.setRequestProperty("Origin", "https://music.163.com");
            }
            if (cookieHeader != null && !cookieHeader.isBlank()) {
                conn.setRequestProperty("Cookie", cookieHeader);
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }

            int status = conn.getResponseCode();
            InputStream stream = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            String responseText = "";
            if (stream != null) {
                responseText = com.example.util.SafeUrlPolicy.json(stream);
            }

            String setCookies = null;
            if (collectSetCookie) {
                setCookies = joinSetCookieHeaders(conn);
            }

            JsonObject json = null;
            if (responseText != null && !responseText.isBlank()) {
                try {
                    JsonElement el = JsonParser.parseString(responseText);
                    if (el.isJsonObject()) {
                        json = el.getAsJsonObject();
                    }
                } catch (Exception ignored) {
                }
            }
            return new HttpResult(status, json, setCookies);
        } finally {
            conn.disconnect();
        }
    }

    private record HttpResult(int status, JsonObject json, String setCookies) {
    }

    private static String joinSetCookieHeaders(HttpURLConnection conn) {
        Map<String, List<String>> headers = conn.getHeaderFields();
        if (headers == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !e.getKey().equalsIgnoreCase("Set-Cookie")) {
                continue;
            }
            for (String raw : e.getValue()) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String nv = raw.split(";", 2)[0].trim();
                if (nv.contains("=")) {
                    parts.add(nv);
                }
            }
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private static String extractCookieFromBody(JsonObject root) {
        if (root == null || !root.has("cookie") || root.get("cookie").isJsonNull()) {
            return null;
        }
        JsonElement el = root.get("cookie");
        if (el.isJsonArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonElement item : el.getAsJsonArray()) {
                String raw = item.getAsString();
                if (raw != null && raw.contains("=")) {
                    parts.add(raw.split(";", 2)[0].trim());
                }
            }
            return parts.isEmpty() ? null : String.join("; ", parts);
        }
        return el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static String mergeCookies(String a, String b) {
        Map<String, String> map = new LinkedHashMap<>();
        putCookies(map, a);
        putCookies(map, b);
        if (map.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static void putCookies(Map<String, String> map, String header) {
        if (header == null || header.isBlank()) {
            return;
        }
        for (String part : header.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = p.substring(0, eq).trim();
            String value = p.substring(eq + 1).trim();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("path") || lower.equals("expires") || lower.equals("max-age")
                    || lower.equals("domain") || lower.equals("secure") || lower.equals("httponly")
                    || lower.equals("samesite")) {
                continue;
            }
            if (!name.isEmpty()) {
                map.put(name, value);
            }
        }
    }

    public static String normalizeCookieHeader(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        putCookies(map, raw);
        if (map.isEmpty()) {
            return raw != null ? raw.trim() : "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static String extractCookieValue(String header, String name) {
        if (header == null || name == null) {
            return "";
        }
        for (String part : header.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (p.substring(0, eq).trim().equalsIgnoreCase(name)) {
                return p.substring(eq + 1).trim();
            }
        }
        return "";
    }

    private static String buildEapiCookieHeader(String cookieHeader) {
        return buildEapiCookieHeaderOs(cookieHeader, "16.2", "ios", "9.0.90", "140", "distribution");
    }

    /** sky/全景声：杜比与沉浸环绕需 PC 端 cookie（os=pc）才返回正常码率。 */
    private static String buildEapiCookieHeaderPc(String cookieHeader) {
        return buildEapiCookieHeaderOs(cookieHeader,
                "Microsoft-Windows-10-Professional-build-19045-64bit",
                "pc", "3.0.16", "140", "netease");
    }

    private static String buildEapiCookieHeaderOs(String cookieHeader, String osver, String os,
            String appver, String versioncode, String channel) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("osver", osver);
        map.put("os", os);
        map.put("appver", appver);
        map.put("versioncode", versioncode);
        map.put("channel", channel);
        putCookies(map, cookieHeader);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() == null || e.getValue().isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static byte[] renderQrPng(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                image.setRGB(x, y, matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
