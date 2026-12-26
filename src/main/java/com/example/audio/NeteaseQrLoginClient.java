package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.MiningQwQMod;
import com.example.audio.netease.EmbeddedNeteaseClient;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 官方直连扫码登录（仅路径 B）。
 * <p>
 * 只通过 {@link EmbeddedNeteaseClient} 访问网易官方，不经过 任何兼容 API 中转。
 */
public final class NeteaseQrLoginClient {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "NeteaseQrLogin-Direct");
        t.setDaemon(true);
        return t;
    });

    private NeteaseQrLoginClient() {
    }

    public enum Status {
        WAITING(801, "等待扫码"),
        SCANNED(802, "已扫码，请在手机上确认"),
        SUCCESS(803, "登录成功"),
        EXPIRED(800, "二维码已过期"),
        ERROR(-1, "登录出错");

        public final int code;
        public final String defaultMessage;

        Status(int code, String defaultMessage) {
            this.code = code;
            this.defaultMessage = defaultMessage;
        }

        public static Status fromCode(int code) {
            return switch (code) {
                case 801 -> WAITING;
                case 802 -> SCANNED;
                case 803 -> SUCCESS;
                case 800 -> EXPIRED;
                default -> ERROR;
            };
        }
    }

    public record QrSession(String unikey, byte[] pngBytes) {
    }

    public record QrCheckResult(Status status, int code, String message, String cookieHeader, String nickname) {
        public boolean isSuccess() {
            return status == Status.SUCCESS && cookieHeader != null && !cookieHeader.isBlank();
        }
    }

    public static CompletableFuture<QrSession> startSessionAsync() {
        return CompletableFuture.supplyAsync(NeteaseQrLoginClient::startSession, EXECUTOR);
    }

    public static CompletableFuture<QrCheckResult> checkAsync(String unikey) {
        return CompletableFuture.supplyAsync(() -> check(unikey), EXECUTOR);
    }

    public static QrSession startSession() {
        try {
            EmbeddedNeteaseClient.QrKeyResult key = EmbeddedNeteaseClient.createQrSession();
            if (key == null || key.unikey() == null || key.unikey().isBlank()) {
                throw new IllegalStateException("官方接口未返回二维码 key");
            }
            if (key.pngBytes() == null || key.pngBytes().length == 0) {
                throw new IllegalStateException("二维码图片生成失败");
            }
            MiningQwQMod.LOGGER.debug("[NeteaseQr-Direct] Session created");
            return new QrSession(key.unikey(), key.pngBytes());
        } catch (Exception e) {
            MiningQwQMod.LOGGER.warn("[NeteaseQr-Direct] startSession failed: {}", MediaDiagnostics.failure(e));
            throw new IllegalStateException("官方扫码会话创建失败: " + MediaDiagnostics.failure(e), e);
        }
    }

    public static QrCheckResult check(String unikey) {
        if (unikey == null || unikey.isBlank()) {
            return new QrCheckResult(Status.ERROR, -1, "缺少 key", null, null);
        }
        try {
            EmbeddedNeteaseClient.QrPollResult poll = EmbeddedNeteaseClient.pollQrLogin(unikey);
            Status status = Status.fromCode(poll.code());
            String message = poll.message() != null ? poll.message() : status.defaultMessage;
            String cookie = poll.cookieHeader();
            if (status == Status.SUCCESS) {
                if (cookie == null || cookie.isBlank()) {
                    return new QrCheckResult(Status.ERROR, poll.code(), "登录成功但未返回 Cookie", null, null);
                }
                cookie = EmbeddedNeteaseClient.normalizeCookieHeader(cookie);
                if (!cookie.toUpperCase().contains("MUSIC_U")) {
                    return new QrCheckResult(Status.ERROR, poll.code(), "Cookie 中无 MUSIC_U", null, null);
                }
            }
            return new QrCheckResult(status, poll.code(), message, cookie, null);
        } catch (Exception e) {
            MiningQwQMod.LOGGER.warn("[NeteaseQr-Direct] check failed: {}", MediaDiagnostics.failure(e));
            return new QrCheckResult(Status.ERROR, -1, MediaDiagnostics.failure(e), null, null);
        }
    }
}
