package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.MiningQwQMod;
import com.example.audio.netease.EmbeddedNeteaseClient;
import com.google.gson.JsonObject;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 官方直连账号展示缓存（昵称 / VIP），不落 Cookie。
 */
public final class NeteaseAccountProfile {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NeteaseAccountProfile");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicReference<Snapshot> SNAPSHOT = new AtomicReference<>(Snapshot.empty());
    private static volatile long lastFetchAtMs;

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

    public static Snapshot get() {
        return SNAPSHOT.get();
    }

    public static void clear() {
        SNAPSHOT.set(Snapshot.empty());
    }

    public static void refreshAsyncIfNeeded(boolean force) {
        NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
        if (!cfg.isAccountBridge() || !cfg.hasCookie()) {
            clear();
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastFetchAtMs < 60_000L && SNAPSHOT.get().hasUser()) {
            return;
        }
        lastFetchAtMs = now;
        String cookie = cfg.getCookie();
        CompletableFuture.supplyAsync(() -> {
            try {
                return EmbeddedNeteaseClient.fetchAccountProfile(cookie);
            } catch (Exception e) {
                MiningQwQMod.LOGGER.debug("[NeteaseAccount] profile fetch failed: {}", MediaDiagnostics.failure(e));
                return null;
            }
        }, EXEC).thenAccept(json -> {
            if (json == null) {
                return;
            }
            Snapshot s = parse(json);
            SNAPSHOT.set(s);
            MiningQwQMod.LOGGER.debug("[NeteaseAccount] Profile refreshed");
        });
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
