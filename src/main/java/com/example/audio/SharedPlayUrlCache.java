package com.example.audio;

import com.example.util.SafeUrlPolicy;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 共享播放直链缓存（客户端）：同场登录玩家分享的取链结果。
 * 未登录玩家播放时优先使用，达到「一人登录、全场同音质」。
 * 直链为网易 CDN 签名链接（时效 12 分钟），仅接受网易域名白名单。
 */
public final class SharedPlayUrlCache {
    public static final long TTL_MS = 12L * 60L * 1000L;
    private static final Map<String, SharedUrl> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<SharedUrl>> EXPECTED = new ConcurrentHashMap<>();

    private SharedPlayUrlCache() {
    }

    public record SharedUrl(String url, String level, int br, long expireAtMs) {
        public boolean valid() {
            return url != null && !url.isBlank() && System.currentTimeMillis() < expireAtMs;
        }
    }

    public static void accept(String songId, String playUrl, String level, int br) {
        if (songId == null || !songId.matches("[0-9]{1,64}") || !isTrustedShareUrl(playUrl)) {
            return;
        }
        String key = songId.trim();
        SharedUrl shared = new SharedUrl(playUrl, level, br, System.currentTimeMillis() + TTL_MS);
        CACHE.values().removeIf(v -> !v.valid());
        if (CACHE.size() >= 256) CACHE.keySet().stream().findFirst().ifPresent(CACHE::remove);
        CACHE.put(key, shared);
        CompletableFuture<SharedUrl> expected = EXPECTED.remove(key);
        if (expected != null) {
            expected.complete(shared);
        }
    }

    public static SharedUrl get(String songId) {
        if (songId == null || songId.isBlank()) {
            return null;
        }
        SharedUrl shared = CACHE.get(songId.trim());
        if (shared == null) {
            return null;
        }
        if (!shared.valid()) {
            CACHE.remove(songId.trim(),shared);
            return null;
        }
        return shared;
    }

    /** 服务端已经请求账号客户端分享该曲，远端物化可进行一次有界等待。 */
    public static void expect(String songId) {
        if (songId == null || !songId.matches("[0-9]{1,64}") || get(songId) != null) {
            return;
        }
        if (EXPECTED.size() >= 256) return;
        String key = songId.trim();
        var wait = new CompletableFuture<SharedUrl>();
        if (EXPECTED.putIfAbsent(key,wait)!=null) return;
        wait.completeOnTimeout(null, 15, TimeUnit.SECONDS).whenComplete((value, error) -> EXPECTED.remove(key, wait));
        var raced=get(key);
        if (raced!=null) wait.complete(raced);
    }

    public static void forget(String key) {
        CACHE.remove(key);
        var wait=EXPECTED.remove(key);
        if (wait!=null) wait.complete(null);
    }

    /**
     * 仅在收到过服务端分享请求时等待；没有请求时立即返回，绝不拖慢普通单机/远程播放。
     */
    public static SharedUrl awaitExpected(String songId, long timeoutMs) {
        SharedUrl available = get(songId);
        if (available != null) {
            return available;
        }
        if (songId == null || songId.isBlank() || timeoutMs <= 0L) {
            return null;
        }
        String key = songId.trim();
        CompletableFuture<SharedUrl> future = EXPECTED.get(key);
        if (future == null) {
            // accept() 可以在初次查询后写入 URL 并移除等待项。
            return get(key);
        }
        try {
            var answer=future.get(timeoutMs, TimeUnit.MILLISECONDS);
            return answer!=null && get(key)==answer ? answer : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    static void clearForTests() { clear(); }

    public static void clear() {
        EXPECTED.values().forEach(wait -> wait.complete(null));
        CACHE.clear();
        EXPECTED.clear();
    }

    public static boolean isTrustedShareUrl(String url) {
        var uri = SafeUrlPolicy.external(url);
        return uri != null && url.length() <= 2048 && uri.getScheme().equalsIgnoreCase("https")
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && SafeUrlPolicy.domain(uri.getHost(), "music.126.net");
    }
}
