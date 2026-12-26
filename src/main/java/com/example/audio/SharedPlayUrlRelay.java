package com.example.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.UUID;

/**
 * 服务端短期保存客户端上报的可信网易直链，供播放前和玩家热加入时补发。
 * 白名单校验由调用方负责；本类只管理有界生命周期。
 */
public final class SharedPlayUrlRelay {
    private final long ttlMs;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashSet<UUID> providers = new LinkedHashSet<>();
    private final Map<String, Request> pending = new LinkedHashMap<>();
    private record Request(UUID player, long since) {}

    public SharedPlayUrlRelay(long ttlMs) {
        this.ttlMs = Math.max(1L, ttlMs);
    }

    public record Entry(String songId, String url, String level, int br, long expireAtMs, UUID owner) {
        public boolean validAt(long nowMs) {
            return songId != null && !songId.isBlank()
                    && url != null && !url.isBlank()
                    && nowMs < expireAtMs;
        }
    }

    public synchronized void volunteer(UUID player) {
        if (player!=null) providers.add(player);
    }

    /** Only a server-selected volunteer may respond. Coalesce simultaneous arrivals. */
    public synchronized UUID request(String song, long now) {
        expire(now);
        if (providers.isEmpty() || song==null || !song.matches("[0-9]{1,64}")
                || entries.containsKey(song) || pending.containsKey(song) || pending.size()>=16) return null;
        UUID player=providers.removeFirst();
        providers.add(player);
        pending.put(song,new Request(player,now));
        return player;
    }

    public synchronized boolean waiting(String song, long now) {
        expire(now);
        return pending.containsKey(song);
    }

    public synchronized boolean decline(UUID player, String song) {
        var request=pending.get(song);
        return request!=null && request.player.equals(player) && pending.remove(song,request);
    }

    public synchronized Entry answer(UUID player,String song,String url,String level,int br,long now) {
        expire(now);
        if (!SharedPlayUrlCache.isTrustedShareUrl(url) || !decline(player,song)) return null;
        return retain(player,song,url,level,br,now);
    }

    /** Only notify listeners about songs currently held for this provider. */
    public synchronized List<String> withdraw(UUID player) {
        if (!providers.remove(player)) return List.of();
        List<String> removed=new ArrayList<>();
        pending.forEach((song,request)->{if (player.equals(request.player)) removed.add(song);});
        entries.forEach((song,entry)->{if (player.equals(entry.owner)) removed.add(song);});
        for (String song:removed) {
            pending.remove(song);
            entries.remove(song);
        }
        return List.copyOf(removed);
    }

    synchronized Entry put(String songId, String url, String level, int br, long nowMs) {
        return retain(null,songId,url,level,br,nowMs);
    }

    private Entry retain(UUID owner,String songId,String url,String level,int br,long nowMs) {
        if (songId == null || songId.isBlank() || url == null || url.isBlank()) {
            return null;
        }
        String key = songId.trim();
        Entry entry = new Entry(key, url.trim(), level != null ? level : "", br,
                safeExpireAt(nowMs),owner);
        expire(nowMs);
        if (entries.size()>=256 && !entries.containsKey(key)) entries.remove(entries.keySet().iterator().next());
        entries.put(key, entry);
        return entry;
    }

    public synchronized Entry get(String songId, long nowMs) {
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

    private void expire(long now) {
        entries.values().removeIf(entry->!entry.validAt(now));
        pending.values().removeIf(request->now<request.since || now-request.since>=15_000L);
    }

    public synchronized List<Entry> snapshot(long nowMs) {
        expire(nowMs);
        return List.copyOf(entries.values());
    }

    public synchronized void clear() {
        pending.clear();
        providers.clear();
        entries.clear();
    }

    private long safeExpireAt(long nowMs) {
        return nowMs > Long.MAX_VALUE - ttlMs ? Long.MAX_VALUE : nowMs + ttlMs;
    }
}
