package com.example.client;

import com.example.util.SafeUrlPolicy;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.util.Locale;

/**
 * 对用户刚刚操作过的 CEF 会话进行顶层 URL 防抖/限频。
 * <p>
 * 该状态机本身不发网络包；调用方只有在显式用户交互后 {@link #arm(long)}，
 * 才可能从 {@link #observe(String, String, long)} 得到需要上报的 http(s) URL。
 */
public final class LiveWebUrlSync {
    static final long INTERACTION_WINDOW_MS = 12_000L;
    static final long SETTLE_MS = 350L;
    static final long MIN_REPORT_INTERVAL_MS = 750L;
    static final int MAX_URL_LENGTH = 2048;

    private long armedUntilMs;
    private long candidateSinceMs;
    private long nextReportAtMs;
    private String candidateUrl = "";
    private String lastReportedUrl = "";

    /** 激活/延长一次由本地用户操作引起的导航观察窗口。 */
    public void arm(long nowMs) {
        if (nowMs > armedUntilMs) {
            candidateUrl = "";
            candidateSinceMs = 0L;
        }
        armedUntilMs = Math.max(armedUntilMs, nowMs + INTERACTION_WINDOW_MS);
    }

    /**
     * @return 稳定且需要上报的新 URL；无上报时返回空串。
     */
    public String observe(@Nullable String liveUrl, @Nullable String authoritativeUrl, long nowMs) {
        if (nowMs > armedUntilMs) {
            clearCandidate();
            return "";
        }

        String live = shareableUrl(liveUrl);
        if (live.isEmpty()) {
            clearCandidate();
            return "";
        }

        String authoritative = shareableUrl(authoritativeUrl);
        if (equivalent(live, authoritative) || equivalent(live, lastReportedUrl)) {
            clearCandidate();
            return "";
        }

        if (!equivalent(live, candidateUrl)) {
            candidateUrl = live;
            candidateSinceMs = nowMs;
            return "";
        }

        if (nowMs - candidateSinceMs < SETTLE_MS || nowMs < nextReportAtMs) {
            return "";
        }

        lastReportedUrl = live;
        nextReportAtMs = nowMs + MIN_REPORT_INTERVAL_MS;
        clearCandidate();
        return live;
    }

    public static String shareableUrl(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) {
            return "";
        }
        try {
            URI uri = SafeUrlPolicy.external(raw);
            if (uri == null) return "";
            String scheme = uri.getScheme();
            if (scheme == null) {
                return "";
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!lowerScheme.equals("http") && !lowerScheme.equals("https")) {
                return "";
            }
            if (uri.getRawAuthority() == null || uri.getRawAuthority().isBlank() || uri.getRawUserInfo() != null) {
                return "";
            }
            if (com.example.audio.StageAudioResolver.isEphemeralVideoCdnUrl(trimmed)) {
                return "";
            }
            return trimmed;
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    /**
     * 联机一起看只同步官方观看页，不带 spm 参数，也不把搜索页或 CDN 当分集地址。
     */
    public static String canonicalWatchPageUrl(@Nullable String raw) {
        String shareable = shareableUrl(raw);
        if (shareable.isEmpty()) {
            return "";
        }
        try {
            URI uri = URI.create(shareable);
            String host = uri.getHost();
            String path = uri.getPath();
            if (host == null || path == null) {
                return shareable;
            }
            String h = host.toLowerCase(Locale.ROOT);
            if (h.endsWith("bilibili.com") || h.equals("b23.tv")) {
                java.util.regex.Matcher bv = java.util.regex.Pattern
                        .compile("/video/(BV[\\w]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(path);
                if (bv.find()) {
                    return "https://www.bilibili.com/video/" + bv.group(1);
                }
                java.util.regex.Matcher ep = java.util.regex.Pattern
                        .compile("/bangumi/play/(ep\\d+|ss\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(path);
                if (ep.find()) {
                    return "https://www.bilibili.com/bangumi/play/" + ep.group(1);
                }
            }
            return shareable;
        } catch (IllegalArgumentException ignored) {
            return shareable;
        }
    }

    private static boolean equivalent(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return stripTrailingSlash(a).equals(stripTrailingSlash(b));
    }

    private static String stripTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/") && result.length() > 8) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private void clearCandidate() {
        candidateUrl = "";
        candidateSinceMs = 0L;
    }
}
