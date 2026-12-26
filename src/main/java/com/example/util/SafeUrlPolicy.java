package com.example.util;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Parsing is cheap on game threads. Resolve hosts only on network workers. */
public final class SafeUrlPolicy {
    private SafeUrlPolicy() {}

    // Local administrator policy. Never accept exceptions supplied by a world, URL or packet.
    record Network(boolean proxy, boolean lan, Set<String> hosts) {
        static Network load() {
            Properties p=new Properties();
            var file=java.nio.file.Path.of("config","miningqwq","network.properties");
            try {
                if (java.nio.file.Files.isRegularFile(file)) {
                    try (var reader=java.nio.file.Files.newBufferedReader(file)) { p.load(reader); }
                }
            } catch (IOException | IllegalArgumentException invalid) {
                return new Network(false,false,Set.of());
            }
            var names=new HashSet<String>();
            for (String name:p.getProperty("privateHosts","").split(",")) {
                if (!name.isBlank()) names.add(name.strip().toLowerCase(Locale.ROOT));
            }
            return new Network(Boolean.parseBoolean(p.getProperty("allowFakeIp")),
                    Boolean.parseBoolean(p.getProperty("allowPrivateAddresses")),Set.copyOf(names));
        }

        boolean permits(String host, InetAddress addr) {
            if (publicAddress(addr)) return true;
            byte[] ip=addr.getAddress();
            if (ip.length!=4 || addr.isLoopbackAddress() || addr.isAnyLocalAddress()
                    || addr.isMulticastAddress() || addr.isLinkLocalAddress()) return false;
            int a=ip[0]&255, b=ip[1]&255;
            if (a==198 && (b==18 || b==19))
                return proxy && !host.matches("[0-9.]+") && host.indexOf(':')<0;
            return lan && hosts.contains(host.toLowerCase(Locale.ROOT))
                    && (addr.isSiteLocalAddress() || a==100 && b>=64 && b<128);
        }
    }
    private static final Network NETWORK=Network.load();


    public static boolean domain(String host, String suffix) {
        if (host == null) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals(suffix) || lower.endsWith("." + suffix);
    }

    public static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isLoopbackAddress()
                || address.isMulticastAddress() || address.isSiteLocalAddress()) return false;
        byte[] ip = address.getAddress();
        int first = ip[0] & 255, second = ip[1] & 255;
        if (ip.length == 16) return (first & 0xe0) == 0x20;
        return first > 0 && first < 224 && !(first == 100 && second >= 64 && second < 128)
                && !(first == 198 && (second == 18 || second == 19));
    }

    public static URI external(String raw) {
        return external(raw, false);
    }

    static URI external(String raw, boolean publishing) {
        if (raw == null || raw.isBlank() || raw.length() > 4096 || raw.indexOf('\\') >= 0
                || raw.chars().anyMatch(c -> c <= 32 || c == 127)) return null;
        try {
            URI uri = URI.create(raw);
            String host = uri.getHost();
            if (host == null || uri.getRawUserInfo() != null || uri.getPort() > 65535 || uri.getPort() == 0
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
                return null;
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith(".") || host.contains("%") || domain(host,"localhost") || domain(host,"local")
                    || domain(host, "internal")) return null;
            if (host.startsWith("[") || host.matches("[0-9.]+")) {
                if (!host.startsWith("[") && (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
                        || host.matches(".*\\b0[0-9]+.*"))) return null;
                var address = InetAddress.getByName(host);
                if (publishing ? !publicAddress(address) : !NETWORK.permits(host, address)) return null;
            } else if (!host.contains(".") || host.matches(".*\\.(0x[0-9a-f]+|[0-9]+)")) return null;
            return uri;
        } catch (IllegalArgumentException | UnknownHostException e) {
            return null;
        }
    }

    public static String screen(String value, int limit, boolean lyrics) {
        if (value == null || value.isBlank() || value.length() > limit) return "";
        if (lyrics && value.matches("mqlyrics://v1(\\?id=[0-9]{1,64})?")) return value;
        String url = value.contains(":") ? value : "https://" + value;
        return url.length() <= limit && MediaReferences.shareable(url) ? url : "";
    }

    public static URI resolve(String raw) throws IOException {
        URI uri = external(raw);
        if (uri == null) throw new IOException("Invalid external address");
        for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
            if (!NETWORK.permits(uri.getHost(),a)) {
                byte[] bytes=a.getAddress();
                if (bytes.length==4 && (bytes[0]&255)==198 && ((bytes[1]&254)==18))
                    throw new IOException("检测到代理 Fake-IP，请在 network.properties 启用 allowFakeIp");
                throw new IOException("网络策略禁止访问此地址，请检查域名和内网白名单");
            }
        }
        return uri;
    }

    public static boolean musicLink(String raw) {
        URI uri = external(raw);
        return uri != null && (domain(uri.getHost(), "music.163.com")
                || "163cn.tv".equalsIgnoreCase(uri.getHost()) || domain(uri.getHost(), "music.126.net"));
    }

    public static boolean accountHost(URL url) {
        return "https".equalsIgnoreCase(url.getProtocol()) && (url.getPort() == -1 || url.getPort() == 443)
                && url.getUserInfo() == null && domain(url.getHost(), "music.163.com");
    }

    public static HttpURLConnection get(String raw, String referer) throws IOException {
        return get(raw, referer, ignored -> true);
    }

    public static HttpURLConnection get(String raw, String referer, java.util.function.Predicate<String> allowed)
            throws IOException {
        for (int hop = 0; hop <= 5; hop++) {
            if (!allowed.test(raw)) throw new IOException("Invalid redirect target");
            URI uri = resolve(raw);
            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            try {
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(10000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 MiningQwQ/1.0");
                if (referer != null) conn.setRequestProperty("Referer", referer);
                int code = conn.getResponseCode();
                if (code / 100 == 2) return conn;
                String loc = conn.getHeaderField("Location");
                if (code / 100 != 3 || loc == null) throw new IOException("HTTP " + code);
                raw = uri.resolve(loc).toString();
            } catch (IOException | RuntimeException e) {
                conn.disconnect();
                throw e;
            }
            conn.disconnect();
        }
        throw new IOException("Redirect limit exceeded");
    }

    public static byte[] read(InputStream in, int max) throws IOException {
        try (in) {
            byte[] data = in.readNBytes(max + 1);
            if (data.length > max) throw new IOException("Response too large");
            return data;
        }
    }

    public static String json(InputStream in) throws IOException {
        return new String(read(in, 4 * 1024 * 1024), StandardCharsets.UTF_8);
    }

    public static String digest(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
