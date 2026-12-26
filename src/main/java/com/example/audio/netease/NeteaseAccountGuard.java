package com.example.audio.netease;

import com.example.MiningQwQMod;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 官方账号链路防护：直链缓存、请求去抖、401/403 熔断。
 * <p>
 * 仅作用于路径 B（Embedded 官方直连），降低风控触发与无意义重复取链。
 */
public final class NeteaseAccountGuard {
    /** CDN 直链缓存有效期（网易外链通常约 20–30 分钟量级，取偏保守） */
    public static final long URL_CACHE_TTL_MS = 12L * 60L * 1000L;
    /** 同一 songId 最小取链间隔 */
    public static final long MIN_RESOLVE_INTERVAL_MS = 2_500L;
    /** 熔断时长 */
    public static final long CIRCUIT_OPEN_MS = 10L * 60L * 1000L;
    /** 音质阶梯最大尝试档数（含首选） */
    public static final int MAX_QUALITY_ATTEMPTS = 3;

    private static final Map<String, CachedUrl> URL_CACHE = new ConcurrentHashMap<>();
    private static volatile long accountGeneration;
    private static final Map<String, Long> LAST_RESOLVE_AT = new ConcurrentHashMap<>();
    private static final AtomicLong CIRCUIT_OPEN_UNTIL = new AtomicLong(0L);
    private static final AtomicReference<String> CIRCUIT_REASON = new AtomicReference<>("");

    private NeteaseAccountGuard() {
    }

    public record CachedUrl(String url, String level, int br, boolean trial, long expireAtMs) {
        public boolean valid() {
            return url != null && !url.isBlank() && System.currentTimeMillis() < expireAtMs;
        }
    }

    /** 缓存 key：songId + 音质档，切档后不会命中旧档直链。 */
    private static String cacheKey(String songId, String level) {
        String safeLevel = level != null && !level.isBlank() ? level : "standard";
        return songId.trim() + "|" + safeLevel;
    }

    public static CachedUrl getCachedUrl(String songId, String level) {
        if (songId == null || songId.isBlank()) {
            return null;
        }
        String key = cacheKey(songId, level);
        CachedUrl cached = URL_CACHE.get(key);
        if (cached == null) {
            return null;
        }
        if (!cached.valid()) {
            URL_CACHE.remove(key, cached);
            return null;
        }
        return cached;
    }

    public static long generation() { return accountGeneration; }

    static synchronized void cacheIfCurrent(long request, String songId, String url, String level, int br, boolean trial) {
        if (request==accountGeneration) putCachedUrl(songId,url,level,br,trial);
    }

    public static synchronized void putCachedUrl(String songId, String url, String level, int br, boolean trial) {
        if (songId == null || songId.isBlank() || url == null || url.isBlank()) {
            return;
        }
        if (URL_CACHE.size() >= 512) {
            URL_CACHE.values().removeIf(entry -> !entry.valid());
            if (URL_CACHE.size() >= 512) URL_CACHE.keySet().stream().findFirst().ifPresent(URL_CACHE::remove);
        }
        URL_CACHE.put(cacheKey(songId, level), new CachedUrl(url, level, br, trial,
                System.currentTimeMillis() + URL_CACHE_TTL_MS));
    }

    public static void invalidateUrl(String songId) {
        if (songId == null || songId.isBlank()) {
            return;
        }
        String prefix = songId.trim() + "|";
        URL_CACHE.keySet().removeIf(key -> key.startsWith(prefix));
    }

    public static synchronized void clearUrlCache() {
        accountGeneration++;
        URL_CACHE.clear();
        LAST_RESOLVE_AT.clear();
    }

    /**
     * @return null 表示允许请求；非 null 为应跳过原因（冷却中等）
     */
    public static String checkResolveAllowed(String songId) {
        if (isCircuitOpen()) {
            long remain = Math.max(0L, CIRCUIT_OPEN_UNTIL.get() - System.currentTimeMillis());
            return "账号链路熔断中（" + formatRemain(remain) + "）: " + CIRCUIT_REASON.get();
        }
        if (songId == null || songId.isBlank()) {
            return null;
        }
        Long last = LAST_RESOLVE_AT.get(songId.trim());
        if (last != null) {
            long elapsed = System.currentTimeMillis() - last;
            if (elapsed < MIN_RESOLVE_INTERVAL_MS) {
                return "取链冷却中 " + (MIN_RESOLVE_INTERVAL_MS - elapsed) + "ms";
            }
        }
        return null;
    }

    public static void markResolved(String songId) {
        if (songId != null && !songId.isBlank()) {
            long now = System.currentTimeMillis();
            if (LAST_RESOLVE_AT.size() >= 512) {
                LAST_RESOLVE_AT.values().removeIf(time -> now - time >= MIN_RESOLVE_INTERVAL_MS);
                if (LAST_RESOLVE_AT.size() >= 512)
                    LAST_RESOLVE_AT.keySet().stream().findFirst().ifPresent(LAST_RESOLVE_AT::remove);
            }
            LAST_RESOLVE_AT.put(songId.trim(), now);
        }
    }

    public static boolean isCircuitOpen() {
        long until = CIRCUIT_OPEN_UNTIL.get();
        if (until <= 0L) {
            return false;
        }
        if (System.currentTimeMillis() >= until) {
            CIRCUIT_OPEN_UNTIL.compareAndSet(until, 0L);
            CIRCUIT_REASON.set("");
            return false;
        }
        return true;
    }

    static synchronized void tripIfCurrent(long request) {
        if (request==accountGeneration) tripCircuit("鉴权失败");
    }

    public static void tripCircuit(String reason) {
        long until = System.currentTimeMillis() + CIRCUIT_OPEN_MS;
        CIRCUIT_OPEN_UNTIL.set(until);
        // Never retain response text in a client status line, crash report or log.
        String msg = "鉴权失败";
        CIRCUIT_REASON.set(msg);
        MiningQwQMod.LOGGER.warn("[NeteaseAccountGuard] circuit OPEN for {}ms: {}", CIRCUIT_OPEN_MS, msg);
    }

    public static void resetCircuit() {
        CIRCUIT_OPEN_UNTIL.set(0L);
        CIRCUIT_REASON.set("");
        MiningQwQMod.LOGGER.info("[NeteaseAccountGuard] circuit reset");
    }

    public static String circuitSummary() {
        if (!isCircuitOpen()) {
            return "";
        }
        long remain = Math.max(0L, CIRCUIT_OPEN_UNTIL.get() - System.currentTimeMillis());
        return "熔断 " + formatRemain(remain) + " · " + CIRCUIT_REASON.get();
    }

    public static boolean looksLikeAuthFailure(int httpStatus, String bodyOrMessage) {
        if (httpStatus == 401 || httpStatus == 403) {
            return true;
        }
        if (bodyOrMessage == null || bodyOrMessage.isBlank()) {
            return false;
        }
        String m = bodyOrMessage.toLowerCase(Locale.ROOT);
        if (m.stripLeading().startsWith("{")) {
            try {
                var root = com.google.gson.JsonParser.parseString(m).getAsJsonObject();
                if (root.has("code")) {
                    int code = root.get("code").getAsInt();
                    if (code == 301 || code == 302 || code == 401 || code == 403) return true;
                }
                var message = root.has("message") ? root.get("message") : root.get("msg");
                m = message != null && message.isJsonPrimitive() ? message.getAsString() : "";
            } catch (RuntimeException malformed) {
                return false;
            }
        }
        return m.contains("notlogin")
                || m.contains("not login")
                || m.contains("未登录") || m.contains("登录失效")
                || m.contains("请先登录")
                || m.contains("token") && m.contains("invalid");
    }

    private static String formatRemain(long ms) {
        long sec = Math.max(1L, ms / 1000L);
        if (sec < 60) {
            return sec + "s";
        }
        return (sec / 60) + "m" + (sec % 60) + "s";
    }
}
