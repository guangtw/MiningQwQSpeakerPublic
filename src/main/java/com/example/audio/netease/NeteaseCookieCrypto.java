package com.example.audio.netease;

import com.example.util.MediaDiagnostics;
import com.example.MiningQwQMod;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Cookie 本地加密：AES-GCM，新密钥在本机随机生成，仅迁移历史配置时读取旧格式。
 * <p>
 * 目标是避免 {@code netease_source.json} 明文泄露 {@code MUSIC_U}；
 * 不能防御「同一用户账户下的恶意程序」——该程序可读本地密钥文件。
 */
public final class NeteaseCookieCrypto {
    private static final String PREFIX = "v2:";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_LEN = 12;
    private static final String APP_SALT = "miningqwq-netease-cookie-v1";

    private NeteaseCookieCrypto() {
    }

    public static boolean isEncryptedBlob(String raw) {
        return raw != null && (raw.startsWith(PREFIX) || raw.startsWith("v1:")) && raw.length() > PREFIX.length() + 16;
    }

    public static String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return "";
        }
        try {
            byte[] iv = new byte[IV_LEN];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, localKey(true), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buf = ByteBuffer.allocate(iv.length + cipherBytes.length);
            buf.put(iv);
            buf.put(cipherBytes);
            return PREFIX + Base64.getEncoder().encodeToString(buf.array());
        } catch (Exception e) {
            MiningQwQMod.LOGGER.error("[NeteaseCookieCrypto] encrypt failed: {}", MediaDiagnostics.failure(e));
            // 加密失败时不回退写明文，避免误存
            throw new IllegalStateException("Cookie 加密失败: " + e.getMessage(), e);
        }
    }

    public static String decrypt(String blob) {
        if (blob == null || blob.isBlank()) {
            return "";
        }
        if (!isEncryptedBlob(blob)) {
            // 兼容历史明文
            return blob.trim();
        }
        try {
            byte[] all = Base64.getDecoder().decode(blob.substring(PREFIX.length()));
            if (all.length <= IV_LEN + 16) {
                throw new IllegalArgumentException("密文过短");
            }
            byte[] iv = new byte[IV_LEN];
            System.arraycopy(all, 0, iv, 0, IV_LEN);
            byte[] cipherBytes = new byte[all.length - IV_LEN];
            System.arraycopy(all, IV_LEN, cipherBytes, 0, cipherBytes.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, blob.startsWith(PREFIX) ? localKey(false) : deriveKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(cipherBytes);
            return new String(plain, StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            MiningQwQMod.LOGGER.warn("[NeteaseCookieCrypto] decrypt failed (wrong machine/user?): {}", MediaDiagnostics.failure(e));
            return "";
        }
    }

    private static synchronized SecretKey localKey(boolean create) throws java.io.IOException {
        var dir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("miningqwq");
        var path = dir.resolve("netease_public.key");
        if (create && !java.nio.file.Files.exists(path)) {
            java.nio.file.Files.createDirectories(dir);
            var temp = java.nio.file.Files.createTempFile(dir, "netease-key-", ".tmp");
            try {
                com.example.audio.NeteaseAudioSourceConfig.hardenFilePermissions(temp);
                if (com.example.audio.NeteaseAudioSourceConfig.isLastPermissionHardenFailed())
                    throw new java.io.IOException("Cannot protect key file");
                byte[] key = new byte[32];
                new SecureRandom().nextBytes(key);
                java.nio.file.Files.write(temp, key);
                java.nio.file.Files.move(temp, path);
            } finally {
                java.nio.file.Files.deleteIfExists(temp);
            }
        }
        if (java.nio.file.Files.isSymbolicLink(path) || java.nio.file.Files.size(path) != 32)
            throw new java.io.IOException("Invalid key file");
        return new SecretKeySpec(java.nio.file.Files.readAllBytes(path), "AES");
    }

    private static SecretKey deriveKey() {
        try {
            String material = String.join("|",
                    APP_SALT,
                    safeProp("user.name"),
                    safeProp("user.home"),
                    safeProp("os.name"),
                    safeProp("os.arch"),
                    System.getenv("COMPUTERNAME") != null ? System.getenv("COMPUTERNAME") : "",
                    System.getenv("USERNAME") != null ? System.getenv("USERNAME") : "");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(material.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("派生 Cookie 密钥失败", e);
        }
    }

    private static String safeProp(String key) {
        try {
            String v = System.getProperty(key);
            return v != null ? v.toLowerCase(Locale.ROOT) : "";
        } catch (Exception e) {
            return "";
        }
    }
}
