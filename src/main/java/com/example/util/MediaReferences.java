package com.example.util;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Links that may leave this machine and survive a world save. Never use this
 * to approve a connection. Worker-side DNS and redirect checks still apply.
 */
public final class MediaReferences {
    private MediaReferences() {}

    // Match field boundaries, including SPA fragments, matrix parameters, nested
    // redirects and path-style grants. Avoid substring matches on titles/filenames.
    private static final Pattern SECRETS = Pattern.compile(
            "(?:^|[?&#;/=~])\\s*(?:[a-z0-9_.-]{0,80}(?:token|signature|credential[s]?|password|secret|sessionid|session_id|cookie)"
            + "|auth(?:orization|entication|[_-]?key)?|bearer|code|ticket|jwt|sid|session|jsessionid|captcha"
            + "|pass(?:wd|code)?|pwd|csrf|nonce|access[_-]?key(?:[_-]?id)?|api[_-]?key|key|key-pair-id|secure"
            + "|sig|sign|hmac|policy|expires?|deadline|exp|wstime|wssecret|hdnea|hdntl|txsecret|txtime|skey"
            + "|x-(?:amz|goog|oss)-[a-z-]+|ossaccesskeyid|awsaccesskeyid|googleaccessid|x-ms-[a-z-]+)"
            + "(?:\\s*\\[\\s*\\])?\\s*(?:[=:/]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENCODED = Pattern.compile("%[0-9A-Fa-f]{2}");
    private static final Pattern NESTED = Pattern.compile("(?i)(?:[?&#;=/](?:(?:https?|file):)?//|//[^/?#&]*@)");
    private static final Pattern ART = Pattern.compile("p[0-9]+\\.music\\.126\\.net");

    public static boolean shareable(String raw) {
        URI uri = SafeUrlPolicy.external(raw, true);
        if (uri == null || videoCdn(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (SafeUrlPolicy.domain(host, "music.126.net") && !ART.matcher(host).matches()
                || host.contains("jdymusic")) return false;

        String text = raw;
        for (int depth = 0; ; depth++) {
            if (SECRETS.matcher(text).find() || NESTED.matcher(text).find()
                    || text.indexOf('\\') >= 0 || text.chars().anyMatch(Character::isISOControl)) return false;
            if (!ENCODED.matcher(text).find()) return true;
            if (depth == 4) return false;
            try {
                text = URLDecoder.decode(text, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) {
                return false;
            }
        }
    }

    public static boolean videoCdn(URI uri) {
        String host = uri.getHost();
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        return h.contains("bilivideo") || h.endsWith("googlevideo.com") || h.contains("upos-")
                || path.endsWith(".m4s") || path.endsWith(".flv");
    }

    // Automatic navigation and media discovery should not copy arbitrary query
    // values. Manually submitted public links may use a larger range of players.
    private static final String FIELD =
            "(?:id|v|p|t|track|aid|bvid|cid|ep|season_id|page|index|start|list|playlist|quality|format|lang|spm|spm_id_from|from_spmid|from|keyword)";
    private static final Pattern WATCH = Pattern.compile(FIELD + "=[^&;#?/=:]{0,256}", Pattern.CASE_INSENSITIVE);

    public static boolean automatic(String raw) {
        if (!shareable(raw) || raw.length() > 2048 || raw.indexOf('#') >= 0) return false;
        int q = raw.indexOf('?');
        if (q < 0) return true;
        for (String pair : raw.substring(q + 1).split("&", -1)) {
            if (!WATCH.matcher(pair).matches()) return false;
        }
        return true;
    }

    /** Only filtered links may reach the page's title. Re-check on the Java side before sending. */
    public static final String PROBE_FILTER = """
            function publishable(raw){
              try {
                if (!raw || raw.length>2048 || raw.includes('#')) return false;
                const u=new URL(raw), h=u.hostname;
                if (!/^https?:$/.test(u.protocol) || u.username || u.password || !h.includes('.') ||
                    /^(?:[0-9.]+|\\[)|\\.$|\\.(?:localhost|internal|local)$|bilivideo|googlevideo|upos-|jdymusic|\\.music\\.126\\.net$/i.test(h)) return false;
                if (u.search && !u.search.slice(1).split('&').every(pair=>/^@field@$/i.test(pair))) return false;
                for(let depth=0;;depth++) {
                  if (/@secret@/i.test(raw) || /@nested@/i.test(raw) || /[\\\\\\x00-\\x1f\\x7f]/.test(raw)) return false;
                  if (!/%[a-f0-9]{2}/i.test(raw)) return true;
                  if (depth==4) return false;
                  raw=decodeURIComponent(raw.replace(/\\+/g,' '));
                }
              } catch (e) { return false; }
            }
            """
            .replace("@field@", WATCH.pattern().replace("/", "\\/"))
            .replace("@secret@", SECRETS.pattern().replace("/", "\\/"))
            .replace("@nested@", NESTED.pattern().replace("(?i)", "").replace("/", "\\/"));
}
