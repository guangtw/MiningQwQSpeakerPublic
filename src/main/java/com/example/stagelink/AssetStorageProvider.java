package com.example.stagelink;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.IntConsumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Path-style S3 with private reads by default. Sign only canonical content addresses. */
final class AssetStorageProvider {
    static final String MIME="application/octet-stream";
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'",Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final HexFormat HEX=HexFormat.of();
    private final String key, secret, region;
    final String root, publicBase;
    final long maxObject;
    final boolean checksum;
    private final Semaphore workers=new Semaphore(8);

    static AssetStorageProvider create(Properties p) {
        if (!p.containsKey("s3.endpoint")) return null;
        try { return new AssetStorageProvider(p); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private AssetStorageProvider(Properties p) {
        String bucket=StageServices.value(p,"s3.bucket");
        key=StageServices.value(p,"s3.accessKeyId");
        secret=StageServices.value(p,"s3.secretAccessKey");
        region=p.getProperty("s3.region","auto").strip();
        int limit=Integer.parseInt(p.getProperty("s3.maxObjectMb","128").strip());
        if (!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") || bucket.contains("..")
                || !key.matches("[A-Za-z0-9_-]{3,128}") || secret.isBlank() ||
                !region.matches("[a-z0-9-]{1,64}") || limit<1 || limit>128) throw new IllegalArgumentException();
        maxObject=limit*1_048_576L;
        var endpoint=StageServices.endpoint(StageServices.value(p,"s3.endpoint"));
        root=endpoint+"/"+bucket;
        String cdn=StageServices.value(p,"s3.publicBaseUrl");
        publicBase=cdn.isEmpty() ? "" : StageServices.endpoint(cdn).toString();
        if (root.length()>500 || publicBase.length()>500) throw new IllegalArgumentException();
        // Some compatible stores only implement SHA256 for multipart uploads.
        checksum=Boolean.parseBoolean(p.getProperty("s3.checksum",
                endpoint.getHost().endsWith(".r2.cloudflarestorage.com") ? "false" : "true"));
    }

    private static byte[] mac(byte[] key,String text) {
        try {
            var h=Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(key,"HmacSHA256"));
            return h.doFinal(text.getBytes(UTF_8));
        } catch (GeneralSecurityException unavailable) { throw new IllegalStateException(unavailable); }
    }

    static String checksum(Asset asset) {
        return Base64.getEncoder().encodeToString(HEX.parseHex(asset.name().substring(0,64)));
    }

    static String object(Asset key) { return "/assets/"+key.name(); }

    URI get(Asset asset) {
        if (!publicBase.isEmpty()) return URI.create(publicBase+object(asset));
        return sign("GET",asset,0,Instant.now());
    }

    URI sign(String method,Asset asset,long bytes,Instant time) {
        if (!Set.of("HEAD","GET","PUT").contains(method)) throw new IllegalArgumentException();
        return presign(method,object(asset),checksum(asset),bytes,time);
    }

    private URI presign(String method,String path,String sha256,long bytes,Instant time) {
        String stamp=DATE.format(time);
        String day=stamp.substring(0,8);
        String scope=day+"/"+region+"/s3/aws4_request";
        URI uri=URI.create(root+path);
        var headers=new TreeMap<String,String>();
        headers.put("host",uri.getRawAuthority());
        if ("PUT".equals(method)) {
            if (bytes<16 || bytes>maxObject) throw new IllegalArgumentException();
            headers.put("content-length",Long.toString(bytes));
            headers.put("content-type",MIME);
            headers.put("if-none-match","*");
            if (checksum) headers.put("x-amz-checksum-sha256",sha256);
        }
        String names=String.join(";",headers.keySet());
        String query="X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential="+key+"%2F"+scope.replace("/","%2F")
                +"&X-Amz-Date="+stamp+"&X-Amz-Expires=300&X-Amz-SignedHeaders="+names.replace(";","%3B");
        var canonical=new StringBuilder(method).append('\n').append(uri.getRawPath()).append('\n')
                .append(query).append('\n');
        headers.forEach((name,value)->canonical.append(name).append(':').append(value).append('\n'));
        canonical.append('\n').append(names).append("\nUNSIGNED-PAYLOAD");
        String digest=HEX.formatHex(Asset.digest().digest(canonical.toString().getBytes(UTF_8)));
        byte[] date=mac(("AWS4"+secret).getBytes(UTF_8),day);
        byte[] signingKey=mac(mac(mac(date,region),"s3"),"aws4_request");
        String signature=HEX.formatHex(mac(signingKey,"AWS4-HMAC-SHA256\n"+stamp+"\n"+scope+"\n"+digest));
        return URI.create(uri+"?"+query+"&X-Amz-Signature="+signature);
    }

    /** Fixed-size operator probe. The delete operation is private and cannot address a song. */
    String probe() {
        if (!workers.tryAcquire()) return "busy";
        try {
            byte[] payload = new byte[16];
            new java.security.SecureRandom().nextBytes(payload);
            byte[] digest = Asset.digest().digest(payload);
            String path = "/assets/check-" + HEX.formatHex(digest) + ".bin";
            String hash = Base64.getEncoder().encodeToString(digest);
            int put = probeRequest("PUT",path,hash,payload);
            if (put<200 || put>=300) return switch(put) {
                case 401,403 -> "denied";
                case 404 -> "bucket";
                case 400,405,501 -> "protocol";
                default -> "write";
            };
            int get, delete;
            try {
                get = probeRequest("GET",path,hash,payload);
            } finally {
                delete = probeRequest("DELETE",path,hash,payload);
            }
            if (delete<200 || delete>=300) return "cleanup";
            if (get==200) return publicBase.isEmpty() ? "ok" : "public";
            if (get==409) return "mismatch";
            return publicBase.isEmpty() ? "read" : "cdn";
        } finally {
            workers.release();
        }
    }

    private int probeRequest(String method,String path,String hash,byte[] payload) {
        HttpURLConnection conn=null;
        try {
            var target = "GET".equals(method) && !publicBase.isEmpty() ? URI.create(publicBase+path)
                    : presign(method,path,hash,payload.length,Instant.now());
            conn=(HttpURLConnection)target.toURL().openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(4000);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            if ("PUT".equals(method)) {
                conn.setRequestProperty("Content-Type",MIME);
                conn.setRequestProperty("If-None-Match","*");
                if (checksum) conn.setRequestProperty("x-amz-checksum-sha256",hash);
                conn.setFixedLengthStreamingMode(payload.length);
                conn.setDoOutput(true);
                try (var out=conn.getOutputStream()) { out.write(payload); }
            }
            int status=conn.getResponseCode();
            if (status==200 && "GET".equals(method)) {
                try (var in=conn.getInputStream()) {
                    if (!Arrays.equals(payload,in.readNBytes(17))) return 409;
                }
            }
            return status;
        } catch (IOException | RuntimeException failed) { return 0; }
        finally { if (conn!=null) conn.disconnect(); }
    }

    /** Check existence before granting an upload, then verify the size after it. Never download on the game server. */
    private int head(Asset asset,long size) {
        try {
            var conn=(HttpURLConnection)sign("HEAD",asset,0,Instant.now()).toURL().openConnection();
            try {
                conn.setRequestMethod("HEAD");
                conn.setUseCaches(false);
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(4000);
                conn.setInstanceFollowRedirects(false);
                int status=conn.getResponseCode();
                if (status==200 && conn.getContentLengthLong()!=size) return 409;
                return status;
            } finally { conn.disconnect(); }
        } catch (IOException | RuntimeException unavailable) { return 0; }
    }

    void check(Asset asset,long size,IntConsumer response) {
        StageServices services=StageServices.get();
        if (!workers.tryAcquire()) { response.accept(429); return; }
        StageServices.IO.execute(()->{
            int code;
            try { code=head(asset,size); }
            finally { workers.release(); }
            if (StageServices.get()==services)
                services.main.execute(()->{ if (StageServices.get()==services) response.accept(code); });
        });
    }
}
