package com.example.audio;

import com.example.MiningQwQMod;
import com.example.audio.netease.NeteaseAccountGuard;
import com.example.audio.netease.NeteaseCookieCrypto;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 网易云音源配置：两套方案共存，可随时切换。
 *
 * <p>配置文件：{@code config/miningqwq/netease_source_public.json}
 *
 * <p>两条路径隔离：
 * <ul>
 *   <li>remote：仅 {@code apiBaseUrl} 中转，永不带 Cookie</li>
 *   <li>account：官方直连 eapi/weapi + Cookie，永不访问中转</li>
 * </ul>
 * 专用服由服务端配置决定用哪条路径。
 */
public final class NeteaseAudioSourceConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String DEFAULT_API_BASE = "";
    public static final String DEFAULT_QUALITY = "hires";

    private static final Object LOCK = new Object();
    private static volatile NeteaseAudioSourceConfig instance;
    private static volatile boolean loaded;

    @SerializedName("mode")
    private String modeId = NeteaseSourceMode.REMOTE_PUBLIC.getId();

    @SerializedName("apiBaseUrl")
    private String apiBaseUrl = DEFAULT_API_BASE;

    /**
     * 内存中的 Cookie 明文（例如 {@code MUSIC_U=xxx; __csrf=yyy}）。
     * <b>不会</b>写入磁盘；落盘字段为 {@link #cookieEnc}。
     * 仅 ACCOUNT_BRIDGE 使用；勿提交仓库或发往公网中转。
     */
    private transient String cookie = "";

    /**
     * AES-GCM 加密后的 Cookie（前缀 {@code v1:}）。磁盘唯一存储形态。
     */
    @SerializedName("cookieEnc")
    private String cookieEnc = "";

    /**
     * 历史兼容：旧版明文 cookie 字段。加载后立即迁移到 cookieEnc 并清空。
     */
    @SerializedName("cookie")
    private String legacyCookiePlain = "";

    /**
     * 首选音质（ACCOUNT_BRIDGE）：sky / jymaster / hires / lossless / exhigh / standard
     * sky = 臻品全景声（沉浸环绕，空间音频，SVIP 且曲目支持时可用）
     */
    @SerializedName("preferredQuality")
    private String preferredQuality = DEFAULT_QUALITY;

    /** 最近一次权限收紧是否失败（供 UI 提示） */
    private static volatile boolean lastPermissionHardenFailed;

    /**
     * ACCOUNT_BRIDGE 是否拒绝试听片段，继续尝试下一档音质。
     */
    @SerializedName("rejectTrialInAccountMode")
    private boolean rejectTrialInAccountMode = true;

    private NeteaseAudioSourceConfig() {
    }

    public static NeteaseAudioSourceConfig get() {
        ensureLoaded();
        return instance;
    }

    public static boolean matchesAccount(long generation,String header) {
        synchronized (LOCK) {
            return instance!=null && instance.isAccountBridge() && instance.hasCookie()
                    && instance.getCookie().equals(header) && generation==NeteaseAccountGuard.generation();
        }
    }

    public static void ensureLoaded() {
        if (loaded && instance != null) {
            return;
        }
        synchronized (LOCK) {
            if (loaded && instance != null) {
                return;
            }
            instance = loadFromDisk();
            loaded = true;
        }
    }

    public static void reload() {
        synchronized (LOCK) {
            PlaybackSharing.CLIENT.stop(true);
            instance = loadFromDisk();
            NeteaseAccountGuard.clearUrlCache();
            NeteaseAccountGuard.resetCircuit();
            com.example.audio.netease.EmbeddedNeteaseClient.resetQualityFailures();
            loaded = true;
            MiningQwQMod.LOGGER.info("[NeteaseSource] Reloaded config: mode={}, quality={}, cookie={}",
                    instance.getMode().getId(),
                    instance.getPreferredQuality(),
                    instance.hasCookie() ? ("set(len=" + instance.getCookie().length() + ")") : "empty");
        }
    }

    public static void save(NeteaseAudioSourceConfig config) {
        if (config == null) {
            return;
        }
        synchronized (LOCK) {
            config.normalizeInPlace();
            boolean changed=instance!=null && (instance.getMode()!=config.getMode()
                    || !instance.getCookie().equals(config.getCookie()));
            if (changed) PlaybackSharing.CLIENT.stop(true);
            config.sealCookieForDisk();
            instance = config.copy();
            if (changed) NeteaseAccountGuard.clearUrlCache();
            loaded = true;
            writeToDisk(instance);
            MiningQwQMod.LOGGER.info("[NeteaseSource] Saved config: mode={}, quality={}, api={}, cookie={}",
                    instance.getMode().getId(),
                    instance.getPreferredQuality(),
                    instance.getApiBaseUrl(),
                    instance.hasCookie() ? ("encrypted(len=" + instance.getCookie().length() + ")") : "empty");
            if (lastPermissionHardenFailed) {
                MiningQwQMod.LOGGER.warn("[NeteaseSource] 配置文件权限未能完全收紧，请勿把 config/miningqwq 共享给他人");
            }
        }
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("miningqwq").resolve("netease_source_public.json");
    }

    private static NeteaseAudioSourceConfig loadFromDisk() {
        Path configPath = configPath();
        try {
            if (Files.isRegularFile(configPath)) {
                String json = Files.readString(configPath, StandardCharsets.UTF_8);
                NeteaseAudioSourceConfig parsed = GSON.fromJson(json, NeteaseAudioSourceConfig.class);
                if (parsed != null) {
                    parsed.unsealCookieFromDisk();
                    parsed.normalizeInPlace();
                    // 若仍是明文遗留，立刻改写为加密
                    if (parsed.needsCookieRewrite()) {
                        try {
                            writeToDisk(parsed);
                            MiningQwQMod.LOGGER.info("[NeteaseSource] Migrated plaintext cookie → cookieEnc");
                        } catch (Exception e) {
                            MiningQwQMod.LOGGER.warn("[NeteaseSource] Cookie migration rewrite failed: {}",
                                    e.getMessage());
                        }
                    }
                    return parsed;
                }
            }
        } catch (Exception e) {
            MiningQwQMod.LOGGER.warn("[NeteaseSource] Failed to load config, using defaults: {}", e.getMessage());
        }
        NeteaseAudioSourceConfig defaults = new NeteaseAudioSourceConfig();
        defaults.normalizeInPlace();
        // 首次启动写出默认配置，方便用户发现并编辑
        try {
            writeToDisk(defaults);
        } catch (Exception ignored) {
        }
        return defaults;
    }

    private static void writeToDisk(NeteaseAudioSourceConfig config) {
        Path configPath = configPath();
        try {
            Path parent = configPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            config.sealCookieForDisk();
            // 序列化用副本：transient cookie 不写；legacy 强制空
            NeteaseAudioSourceConfig disk = config.copy();
            disk.sealCookieForDisk();
            disk.legacyCookiePlain = "";
            disk.cookie = "";
            Path pending = Files.createTempFile(parent, "netease-config-", ".tmp");
            try {
                hardenFilePermissions(pending);
                Files.writeString(pending, GSON.toJson(disk), StandardCharsets.UTF_8);
                Files.move(pending, configPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException e) {
            MiningQwQMod.LOGGER.error("[NeteaseSource] Failed to write config: {}", e.getMessage());
        }
    }

    /**
     * 尽量将配置文件权限收紧为仅当前用户可读写。
     */
    public static void hardenFilePermissions(Path path) {
        lastPermissionHardenFailed = false;
        if (path == null || !Files.isRegularFile(path)) {
            return;
        }
        boolean ok = false;
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, perms);
            ok = true;
        } catch (UnsupportedOperationException ignored) {
            // Windows 等非 POSIX
        } catch (Exception e) {
            MiningQwQMod.LOGGER.debug("[NeteaseSource] POSIX chmod skipped: {}", e.getMessage());
        }
        if (!ok) {
            try {
                var view = Files.getFileAttributeView(path, java.nio.file.attribute.AclFileAttributeView.class);
                if (view != null) {
                    var user = path.getFileSystem().getUserPrincipalLookupService()
                            .lookupPrincipalByName(System.getProperty("user.name"));
                    var acl = java.nio.file.attribute.AclEntry.newBuilder()
                            .setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(user)
                            .setPermissions(EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class)).build();
                    view.setAcl(java.util.List.of(acl));
                    ok = true;
                }
            } catch (Exception ex) {
                MiningQwQMod.LOGGER.warn("[NeteaseSource] 无法收紧配置文件权限: {}", ex.getMessage());
                lastPermissionHardenFailed = true;
                return;
            }
        }
        if (!ok) {
            lastPermissionHardenFailed = true;
            MiningQwQMod.LOGGER.warn("[NeteaseSource] 配置文件权限收紧未完全成功: {}", path);
        }
    }

    public static boolean isLastPermissionHardenFailed() {
        return lastPermissionHardenFailed;
    }

    private void unsealCookieFromDisk() {
        String fromEnc = "";
        if (cookieEnc != null && !cookieEnc.isBlank()) {
            fromEnc = NeteaseCookieCrypto.decrypt(cookieEnc);
        }
        String fromLegacy = legacyCookiePlain != null ? legacyCookiePlain.trim() : "";
        if (!fromEnc.isBlank()) {
            this.cookie = fromEnc;
        } else if (!fromLegacy.isBlank()) {
            this.cookie = fromLegacy;
        } else {
            this.cookie = "";
        }
        // 内存里保留 cookie；磁盘字段在 seal 时处理
    }

    private void sealCookieForDisk() {
        String plain = cookie != null ? cookie.trim() : "";
        if (plain.isBlank()) {
            if (NeteaseCookieCrypto.isEncryptedBlob(cookieEnc)) return;
            this.cookieEnc = "";
            this.legacyCookiePlain = "";
            this.cookie = "";
            return;
        }
        try {
            this.cookieEnc = NeteaseCookieCrypto.encrypt(plain);
            this.legacyCookiePlain = "";
            // 内存仍保留明文供运行时
            this.cookie = plain;
        } catch (Exception e) {
            MiningQwQMod.LOGGER.error("[NeteaseSource] Cookie 加密失败，拒绝落盘明文: {}", e.getMessage());
            // 保持内存 cookie，但 cookieEnc 留空避免写坏；writeToDisk 会写空 cookie 字段
            this.legacyCookiePlain = "";
        }
    }

    private boolean needsCookieRewrite() {
        return (legacyCookiePlain != null && !legacyCookiePlain.isBlank())
                || (cookie != null && !cookie.isBlank()
                && (cookieEnc == null || cookieEnc.isBlank()
                || cookieEnc.startsWith("v1:") || !NeteaseCookieCrypto.isEncryptedBlob(cookieEnc)));
    }

    public NeteaseSourceMode getMode() {
        return NeteaseSourceMode.fromId(modeId);
    }

    public void setMode(NeteaseSourceMode mode) {
        if (getMode()!=mode) {
            PlaybackSharing.CLIENT.stop(true);
            NeteaseAccountGuard.clearUrlCache();
        }
        this.modeId = mode != null ? mode.getId() : NeteaseSourceMode.REMOTE_PUBLIC.getId();
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public void setApiBaseUrl(String apiBaseUrl) {
        this.apiBaseUrl = normalizeRelayBase(apiBaseUrl);
    }

    static String normalizeRelayBase(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_API_BASE;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (!("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return DEFAULT_API_BASE;
            }
            return uri.toString().replaceAll("/+$", "");
        } catch (IllegalArgumentException e) {
            return DEFAULT_API_BASE;
        }
    }

    public String getCookie() {
        return cookie != null ? cookie : "";
    }

    public void setCookie(String cookie) {
        PlaybackSharing.CLIENT.stop(true);
        this.cookie = cookie != null ? cookie.trim() : "";
        // 变更 Cookie 后清直链缓存与熔断，避免旧会话污染
        com.example.audio.netease.EmbeddedNeteaseClient.resetQualityFailures();
        NeteaseAccountGuard.clearUrlCache();
        NeteaseAccountGuard.resetCircuit();
        if (this.cookie.isBlank()) {
            this.cookieEnc = "";
            this.legacyCookiePlain = "";
        }
    }

    public boolean hasCookie() {
        String value = getCookie().trim();
        return !value.isEmpty() && (value.contains("MUSIC_U=") || value.matches("(?i).*MUSIC_U\\s*=.*")
                || value.length() >= 16);
    }

    public String getPreferredQuality() {
        return preferredQuality;
    }

    public void setPreferredQuality(String preferredQuality) {
        this.preferredQuality = preferredQuality;
    }

    public boolean isRejectTrialInAccountMode() {
        return rejectTrialInAccountMode;
    }

    public void setRejectTrialInAccountMode(boolean rejectTrialInAccountMode) {
        this.rejectTrialInAccountMode = rejectTrialInAccountMode;
    }

    public boolean isAccountBridge() {
        return getMode() == NeteaseSourceMode.ACCOUNT_BRIDGE;
    }

    /**
     * ACCOUNT_BRIDGE 模式下的音质候选（从首选档起向下兼容）。
     */
    public List<String> qualityLadder() {
        String pref = normalizeQuality(getPreferredQuality());
        String[] order = {"sky", "jymaster", "hires", "lossless", "exhigh", "standard"};
        int start = 0;
        for (int i = 0; i < order.length; i++) {
            if (order[i].equals(pref)) {
                start = i;
                break;
            }
        }
        // 无 SVIP 时 sky/jymaster 往往失败，仍保留在列表里由接口自然降级
        List<String> ladder = new ArrayList<>();
        for (int i = start; i < order.length; i++) {
            ladder.add(order[i]);
        }
        if (ladder.isEmpty()) {
            ladder.add("standard");
        }
        return ladder;
    }

    public static String normalizeQuality(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_QUALITY;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "sky", "atmos", "panorama", "surround", "immersive", "环绕", "沉浸" -> "sky";
            case "jymaster", "master", "svip" -> "jymaster";
            case "hires", "hi-res", "highres", "highest", "hr" -> "hires";
            case "lossless", "flac", "sq", "wl" -> "lossless";
            case "exhigh", "high", "320k", "hq", "320" -> "exhigh";
            case "standard", "normal", "std", "128" -> "standard";
            default -> DEFAULT_QUALITY;
        };
    }

    public static String qualityDisplayName(String level) {
        return switch (normalizeQuality(level)) {
            case "sky" -> "沉浸环绕";
            case "jymaster" -> "超清母带";
            case "hires" -> "Hi-Res";
            case "lossless" -> "无损";
            case "exhigh" -> "极高";
            case "standard" -> "标准";
            default -> level;
        };
    }

    public String summarizeForUi() {
        if (isAccountBridge()) {
            String circuit = NeteaseAccountGuard.circuitSummary();
            return getMode().getDisplayName()
                    + " | 音质 " + qualityDisplayName(getPreferredQuality())
                    + (hasCookie() ? " | Cookie 已加密保存" : " | 待扫码")
                    + " | 直连网易"
                    + (circuit.isBlank() ? "" : " | " + circuit)
                    + (lastPermissionHardenFailed ? " | ⚠权限" : "");
        }
        return getMode().getDisplayName()
                + (apiBaseUrl.isEmpty() ? " | 尚未配置中转地址" : " | " + apiBaseUrl)
                + " | 无 Cookie";
    }

    public NeteaseAudioSourceConfig copy() {
        NeteaseAudioSourceConfig copy = new NeteaseAudioSourceConfig();
        copy.modeId = this.modeId;
        copy.apiBaseUrl = this.apiBaseUrl;
        copy.cookie = this.cookie;
        copy.cookieEnc = this.cookieEnc;
        copy.legacyCookiePlain = "";
        copy.preferredQuality = this.preferredQuality;
        copy.rejectTrialInAccountMode = this.rejectTrialInAccountMode;
        copy.normalizeInPlace();
        return copy;
    }

    private void normalizeInPlace() {
        if (modeId == null || modeId.isBlank()) {
            modeId = NeteaseSourceMode.REMOTE_PUBLIC.getId();
        } else {
            modeId = getMode().getId();
        }
        apiBaseUrl = normalizeRelayBase(apiBaseUrl);
        if (cookie == null) {
            cookie = "";
        } else {
            cookie = cookie.trim();
        }
        if (cookieEnc == null) {
            cookieEnc = "";
        }
        if (legacyCookiePlain == null) {
            legacyCookiePlain = "";
        }
        preferredQuality = normalizeQuality(preferredQuality);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NeteaseAudioSourceConfig that)) {
            return false;
        }
        return rejectTrialInAccountMode == that.rejectTrialInAccountMode
                && Objects.equals(modeId, that.modeId)
                && Objects.equals(apiBaseUrl, that.apiBaseUrl)
                && Objects.equals(getCookie(), that.getCookie())
                && Objects.equals(preferredQuality, that.preferredQuality);
    }

    @Override
    public int hashCode() {
        return Objects.hash(modeId, apiBaseUrl, getCookie(), preferredQuality, rejectTrialInAccountMode);
    }
}
