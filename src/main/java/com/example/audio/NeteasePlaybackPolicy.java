package com.example.audio;

import java.util.Locale;

/**
 * 网易云播放候选与缓存信任策略。
 *
 * <p>账号模式必须先走带 Cookie 的官方取链；匿名 outer 地址以及未标记来源的历史缓存
 * 不能抢在会员链路之前成功。完整来源缓存使用独立文件名，避免与匿名试听缓存碰撞。</p>
 */
public final class NeteasePlaybackPolicy {
    private static final String VERIFIED_FULL_SUFFIX = "_full";

    private final boolean accountFirst;
    private final boolean rejectTrial;

    private NeteasePlaybackPolicy(boolean accountFirst, boolean rejectTrial) {
        this.accountFirst = accountFirst;
        this.rejectTrial = rejectTrial;
    }

    public static NeteasePlaybackPolicy forConfig(boolean accountBridge, boolean hasCookie, boolean rejectTrial) {
        boolean accountFirst = accountBridge && hasCookie;
        return new NeteasePlaybackPolicy(accountFirst, accountFirst && rejectTrial);
    }

    public boolean accountFirst() {
        return accountFirst;
    }

    public boolean allowOriginalBeforeFreshResolve() {
        return !accountFirst;
    }

    public boolean allowOuterFallback() {
        return !rejectTrial;
    }

    public boolean acceptTrialResult() {
        return !rejectTrial;
    }

    public boolean acceptCachedFile(boolean verifiedFull) {
        return !accountFirst || verifiedFull;
    }

    public static String cacheFileName(String baseName, boolean verifiedFull) {
        if (!verifiedFull || baseName == null || baseName.isBlank() || isVerifiedFullCacheName(baseName)) {
            return baseName;
        }
        int dot = baseName.lastIndexOf('.');
        if (dot <= 0) {
            return baseName + VERIFIED_FULL_SUFFIX;
        }
        return baseName.substring(0, dot) + VERIFIED_FULL_SUFFIX + baseName.substring(dot);
    }

    public static boolean isVerifiedFullCacheName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String normalized = fileName.toLowerCase(Locale.ROOT);
        int dot = normalized.lastIndexOf('.');
        String stem = dot > 0 ? normalized.substring(0, dot) : normalized;
        return stem.endsWith(VERIFIED_FULL_SUFFIX);
    }
}
