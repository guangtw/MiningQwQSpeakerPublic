package com.example.audio.netease;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 网易云 weapi / eapi 加密（与 NeteaseCloudMusicApi / Mineradio Bridge 同算法）。
 */
public final class NeteaseCrypto {
    private static final String WEAPI_IV = "0102030405060708";
    private static final String WEAPI_PRESET_KEY = "0CoJUm6Qyw8W8jud";
    private static final String BASE62 =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final BigInteger RSA_MODULUS = new BigInteger(
            "00e0b509687ced76546702928393559386373f97f4bd87010e86e9dc5e9420045ad356246d589f2b55255718489024626d0b2818510a7183371fd1fa5e5c2060680fb1d6a5174550377bac929486b66f7a7227885f85b8e167659a1743a663c1a7fb332f5806759d15b88184a5121634ce09b46fd570bad5bf9d9bc304698a4db447f08e2249884cbba5a84a663b2727764bf15c67832fa85795262b2ff6f7a2c5300c2b74cc3300a5e587265bfa30fe2c4d7772ef64e174c486bb9631a5880a7fa5ae9f9e8a40b532b2963d4ffe1e1",
            16);
    private static final BigInteger RSA_EXP = BigInteger.valueOf(65537);
    private static final String EAPI_KEY = "e82ckenh8dichen8";

    private NeteaseCrypto() {
    }

    public static Map<String, String> weapiEncrypt(String jsonText) {
        String secretKey = randomBase62(16);
        String params = aesCbcBase64(aesCbcBase64(jsonText, WEAPI_PRESET_KEY), secretKey);
        String encSecKey = rsaEncrypt(secretKey);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("params", params);
        out.put("encSecKey", encSecKey);
        return out;
    }

    public static Map<String, String> eapiEncrypt(String apiUri, String jsonText) {
        String message = "nobody" + apiUri + "use" + jsonText + "md5forencrypt";
        String digest = md5Hex(message);
        String payload = apiUri + "-36cd479b6b5-" + jsonText + "-36cd479b6b5-" + digest;
        String params = aesEcbHexUpper(payload, EAPI_KEY);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("params", params);
        return out;
    }

    private static String aesCbcBase64(String plainText, String key) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                    new IvParameterSpec(WEAPI_IV.getBytes(StandardCharsets.UTF_8)));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(encrypted);
        } catch (Exception e) {
            throw new IllegalStateException("weapi AES failed: " + e.getMessage(), e);
        }
    }

    private static String aesEcbHexUpper(String plainText, String key) {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(encrypted.length * 2);
            for (byte b : encrypted) {
                sb.append(String.format("%02X", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("eapi AES failed: " + e.getMessage(), e);
        }
    }

    private static String rsaEncrypt(String text) {
        String reversed = new StringBuilder(text).reverse().toString();
        byte[] bytes = reversed.getBytes(StandardCharsets.UTF_8);
        BigInteger x = BigInteger.ZERO;
        for (byte b : bytes) {
            x = x.shiftLeft(8).add(BigInteger.valueOf(b & 0xff));
        }
        BigInteger y = x.modPow(RSA_EXP, RSA_MODULUS);
        String hex = y.toString(16);
        if (hex.length() < 256) {
            hex = "0".repeat(256 - hex.length()) + hex;
        }
        return hex;
    }

    private static String md5Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 failed", e);
        }
    }

    private static String randomBase62(int len) {
        StringBuilder sb = new StringBuilder(len);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < len; i++) {
            sb.append(BASE62.charAt(r.nextInt(BASE62.length())));
        }
        return sb.toString();
    }
}
