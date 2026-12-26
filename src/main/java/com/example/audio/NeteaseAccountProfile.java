package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.MiningQwQMod;
import com.example.audio.netease.EmbeddedNeteaseClient;
import com.example.audio.netease.NeteaseAccountGuard;
import com.google.gson.JsonObject;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 官方直连账号展示缓存（昵称 / VIP），不落 Cookie。
 */
public final class NeteaseAccountProfile {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NeteaseAccountProfile");
        t.setDaemon(true);
        return t;
    });

    private static final Snapshot EMPTY = Snapshot.empty();
    private static Snapshot snapshot = EMPTY;
    private static long lastFetchAtMs, account;
    private static Object pending;

    private NeteaseAccountProfile() {
    }

    public record Snapshot(String nickname, String userId, boolean vip, String vipLabel) {
        public static Snapshot empty() {
            return new Snapshot("", "", false, "");
        }

        public boolean hasUser() {
            return nickname != null && !nickname.isBlank();
        }

        public String summaryLine() {
            if (!hasUser()) {
                return "";
            }
            return nickname + " · " + (vipLabel != null && !vipLabel.isBlank() ? vipLabel : (vip ? "VIP" : "非会员"));
        }
    }

    public static synchronized Snapshot get() {
        if (account != NeteaseAccountGuard.generation()) clear();
        return snapshot;
    }

    public static synchronized void clear() {
        account = NeteaseAccountGuard.generation();
        pending = null;
        snapshot = EMPTY;
        lastFetchAtMs = 0;
    }

    static synchronized Object begin(long generation, long now, boolean force) {
        if (generation != NeteaseAccountGuard.generation()) return null;
        if (account != generation) clear();
        if (pending != null || (!force && now - lastFetchAtMs < 60_000L && snapshot.hasUser())) return null;
        lastFetchAtMs = now;
        return pending = new Object();
    }

    static synchronized void complete(Object ticket, Snapshot value) {
        if (ticket == null || ticket != pending) return;
        pending = null;
        if (account != NeteaseAccountGuard.generation()) clear();
        else if (value != null) snapshot = value;
    }

    public static void refreshAsyncIfNeeded(boolean force) {
        long generation = NeteaseAccountGuard.generation();
        NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
        if (!cfg.isAccountBridge() || !cfg.hasCookie()) {
            clear();
            return;
        }
        String cookie = cfg.getCookie();
        Object ticket = begin(generation, System.currentTimeMillis(), force);
        if (ticket == null) return;
        CompletableFuture.supplyAsync(() -> {
            if (!NeteaseAudioSourceConfig.matchesAccount(generation,cookie)) return null;
            try {
                JsonObject json = EmbeddedNeteaseClient.fetchAccountProfile(cookie);
                return json != null ? parse(json) : null;
            } catch (Exception e) {
                MiningQwQMod.LOGGER.debug("[NeteaseAccount] profile fetch failed: {}", MediaDiagnostics.failure(e));
                return null;
            }
        }, EXEC).whenComplete((value,error) -> complete(ticket,value));
    }

    private static Snapshot parse(JsonObject root) {
        String nickname = "";
        String userId = "";
        int vipType = 0;
        int redVip = 0;
        try {
            JsonObject profile = null;
            if (root.has("profile") && root.get("profile").isJsonObject()) {
                profile = root.getAsJsonObject("profile");
            } else if (root.has("data") && root.get("data").isJsonObject()) {
                JsonObject data = root.getAsJsonObject("data");
                if (data.has("profile") && data.get("profile").isJsonObject()) {
                    profile = data.getAsJsonObject("profile");
                } else {
                    profile = data;
                }
            }
            if (profile != null) {
                if (profile.has("nickname") && !profile.get("nickname").isJsonNull()) {
                    nickname = profile.get("nickname").getAsString();
                }
                if (profile.has("userId") && !profile.get("userId").isJsonNull()) {
                    userId = String.valueOf(profile.get("userId").getAsLong());
                } else if (profile.has("userName") && !profile.get("userName").isJsonNull()) {
                    userId = profile.get("userName").getAsString();
                }
                if (profile.has("vipType") && !profile.get("vipType").isJsonNull()) {
                    vipType = profile.get("vipType").getAsInt();
                }
            }
            if (root.has("account") && root.get("account").isJsonObject()) {
                JsonObject acc = root.getAsJsonObject("account");
                if ((nickname == null || nickname.isBlank()) && acc.has("userName")) {
                    nickname = acc.get("userName").getAsString();
                }
            }
            // vip 字段多种形态
            if (root.has("vip") && root.get("vip").isJsonObject()) {
                JsonObject vip = root.getAsJsonObject("vip");
                if (vip.has("redVipLevel") && !vip.get("redVipLevel").isJsonNull()) {
                    redVip = vip.get("redVipLevel").getAsInt();
                }
            }
        } catch (Exception ignored) {
        }
        boolean vip = vipType > 0 || redVip > 0;
        String label = vip
                ? (redVip > 0 ? ("黑胶 VIP Lv." + redVip) : "VIP")
                : "非会员";
        if (nickname == null || nickname.isBlank()) {
            nickname = userId.isBlank() ? "已登录" : ("用户 " + userId);
        }
        return new Snapshot(nickname, userId, vip, label);
    }
}
