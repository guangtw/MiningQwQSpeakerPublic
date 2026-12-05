package com.example.audio;

/**
 * 网易云音源方案（两条完全隔离的路径）。
 *
 * <ul>
 *   <li>{@link #REMOTE_PUBLIC}：只走 NeteaseCloudMusicApi 中转，匿名，不带用户 Cookie</li>
 *   <li>{@link #ACCOUNT_BRIDGE}：网易账号直连（模组内 eapi/weapi），Cookie 只发往网易域名，
 *       <b>绝不</b>经过 自建中转</li>
 * </ul>
 */
public enum NeteaseSourceMode {
    REMOTE_PUBLIC("remote", "远程中转 API"),
    ACCOUNT_BRIDGE("account", "网易账号直连");

    private final String id;
    private final String displayName;

    NeteaseSourceMode(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static NeteaseSourceMode fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return REMOTE_PUBLIC;
        }
        String value = raw.trim().toLowerCase();
        if ("account".equals(value)
                || "account_bridge".equals(value)
                || "bridge".equals(value)
                || "cookie".equals(value)) {
            return ACCOUNT_BRIDGE;
        }
        if ("remote".equals(value)
                || "remote_public".equals(value)
                || "public".equals(value)
                || "api".equals(value)
                || "anonymous".equals(value)) {
            return REMOTE_PUBLIC;
        }
        for (NeteaseSourceMode mode : values()) {
            if (mode.id.equalsIgnoreCase(value) || mode.name().equalsIgnoreCase(value)) {
                return mode;
            }
        }
        return REMOTE_PUBLIC;
    }

    public NeteaseSourceMode next() {
        NeteaseSourceMode[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
