package com.example.stagelink;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Only canonical content addresses ever cross the network. */
public record Asset(String uri) {
    public static final long LIMIT = 128L << 20;
    private static final Pattern KEY = Pattern.compile("asset://[0-9a-f]{64}\\.(mp3|wav|flac|ogg|m4a|aac)");

    public Asset {
        if (!valid(uri)) throw new IllegalArgumentException("Invalid StageLink address");
    }

    public static boolean valid(String value) {
        return value != null && KEY.matcher(value).matches();
    }

    public String id() { return "sl-" + uri.substring(8,72); }
    public String name() { return uri.substring(8); }
    public String extension() { return uri.substring(73); }

    public static boolean acceptable(String id, String url, long duration) {
        if (valid(url)) return new Asset(url).id().equals(id) && duration > 0 && duration <= 21_600_000L;
        return !id.startsWith("sl-") && !url.regionMatches(true, 0, "asset:", 0, 6);
    }

    public static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** The bytes are known to be invalid. Other I/O errors must not cause eviction. */
    static final class InvalidContent extends IOException {
        InvalidContent(String message) { super(message); }
    }

    public static Asset inspect(InputStream input, String ext) throws IOException {
        MessageDigest hash = digest();
        byte[] head = input.readNBytes(16);
        if (!matches(head, ext)) throw new InvalidContent("音频格式与文件头不匹配");
        hash.update(head);
        long length = head.length;
        byte[] chunk = new byte[65536];
        for (int n; (n = input.read(chunk)) != -1;) {
            if ((length += n) > LIMIT) throw new InvalidContent("单曲不能超过 128 MiB");
            hash.update(chunk, 0, n);
        }
        return new Asset("asset://" + HexFormat.of().formatHex(hash.digest()) + "." + ext);
    }

    static boolean matches(byte[] head, String ext) {
        if (head.length < 16) return false;
        String s = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
        int flags = head[1] & 255;
        return switch (ext) {
            case "wav" -> s.startsWith("RIFF") && s.startsWith("WAVE",8);
            case "ogg" -> s.startsWith("OggS\0");
            case "flac" -> s.startsWith("fLaC");
            case "m4a" -> s.startsWith("ftyp",4) && s.substring(8,12).matches("M4A |isom|mp4[12]|M4B ");
            case "mp3" -> s.startsWith("ID3") || head[0] == -1 && (flags & 0xe6) == 0xe2;
            case "aac" -> head[0] == -1 && (flags & 0xf6) == 0xf0;
            default -> false;
        };
    }
}
