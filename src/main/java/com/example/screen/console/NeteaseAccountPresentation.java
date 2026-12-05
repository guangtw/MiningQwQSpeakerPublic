package com.example.screen.console;

/** 客户端网易账号与当前音质的纯展示文案。 */
public final class NeteaseAccountPresentation {
    private NeteaseAccountPresentation() {
    }

    public static String accountLine(boolean accountMode, boolean hasCookie, String profileSummary) {
        if (!accountMode) {
            return "账号: 未使用（远程中转）";
        }
        if (!hasCookie) {
            return "账号: 未登录 · 扫码后可请求完整音质";
        }
        if (profileSummary == null || profileSummary.isBlank()) {
            return "账号: 已登录 · 资料同步中";
        }
        return "账号: " + profileSummary.trim();
    }

    public static String qualityLabel(String qualityDisplay, boolean accountMode, boolean hasCookie) {
        String quality = qualityDisplay != null ? qualityDisplay.trim() : "";
        if (!quality.isBlank() && !"未知".equals(quality)) {
            return quality;
        }
        if (!accountMode || !hasCookie) {
            return "未知（未登录或回退链接）";
        }
        return "未知（本次链路未上报）";
    }
}
