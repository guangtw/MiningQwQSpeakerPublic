package com.example.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端短期保存客户端上报的可信网易直链，供播放前和玩家热加入时补发。
 * 白名单校验由调用方负责；本类只管理有界生命周期。
 */
public final class SharedPlayUrlRelay {
    private final long ttlMs;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public SharedPlayUrlRelay(long ttlMs) {
        this.ttlMs = Math.max(1L, ttlMs);
    }

    public record Entry(String songId, String url, String level, int br, long expireAtMs) {
        public boolean validAt(long nowMs) {
            return songId != null && !songId.isBlank()
                    && url != null && !url.isBlank()
                    && nowMs < expireAtMs;
        }
    }

    public Entry put(String songId, String url, String level, int br, long nowMs) {
        if (songId == null || songId.isBlank() || url == null || url.isBlank()) {
            return null;
        }
        String key = songId.trim();
        Entry entry = new Entry(key, url.trim(), level != null ? level : "", br,
                safeExpireAt(nowMs));
        entries.values().removeIf(v -> !v.validAt(nowMs));
        if (entries.size() >= 256) entries.keySet().stream().findFirst().ifPresent(entries::remove);
        entries.put(key, entry);
        return entry;
    }

    public Entry get(String songId, long nowMs) {
        if (songId == null || songId.isBlank()) {
            return null;
        }
        String key = songId.trim();
        Entry entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (!entry.validAt(nowMs)) {
            entries.remove(key, entry);
            return null;
        }
        return entry;
    }

    public List<Entry> snapshot(long nowMs) {
        List<Entry> result = new ArrayList<>();
        for (Map.Entry<String, Entry> mapEntry : entries.entrySet()) {
            Entry entry = mapEntry.getValue();
            if (entry != null && entry.validAt(nowMs)) {
                result.add(entry);
            } else {
                entries.remove(mapEntry.getKey(), entry);
            }
        }
        return List.copyOf(result);
    }

    public void clear() {
        entries.clear();
    }

    private long safeExpireAt(long nowMs) {
        return nowMs > Long.MAX_VALUE - ttlMs ? Long.MAX_VALUE : nowMs + ttlMs;
    }
}
