package com.example.util;

/**
 * 巨幕歌词短协议：只进 BE/同步（&lt;2048），真正 HTML 由各客户端本地渲染。
 * <p>
 * 形如 {@code mqlyrics://v1} 或 {@code mqlyrics://v1?id=123456}。
 * 放在 util 包以便服务端与客户端共用，避免 client 依赖。
 */
public final class StageLyricsUrls {
    public static final String SCHEME = "mqlyrics";
    /** 权威舞台 URL 标记（不含本机路径） */
    public static final String MARKER_URL = "mqlyrics://v1";

    private StageLyricsUrls() {
    }

    public static boolean isLyricsUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String t = url.trim().toLowerCase();
        return t.startsWith(SCHEME + "://") || t.startsWith(SCHEME + ":");
    }

    /** CEF 不能加载本协议时的种子页 */
    public static String cefSeedUrl() {
        return "about:blank";
    }
}
