package com.example.stagelink;

import com.google.gson.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.*;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Server-only TURN secrets. Clients accept short leases only for addresses they approved. */
final class IceServerProvider {
    static final int TTL=3600;
    static final String PUBLIC_STUN="stun:stun.cloudflare.com:3478";
    private static final Gson JSON=new Gson();
    private static final List<String> CLOUD=addresses(PUBLIC_STUN+",stun:stun.cloudflare.com:443,"
            +"turn:turn.cloudflare.com:3478?transport=udp,turn:turn.cloudflare.com:3478?transport=tcp,"
            +"turn:turn.cloudflare.com:443?transport=udp,turn:turn.cloudflare.com:80?transport=tcp,"
            +"turns:turn.cloudflare.com:5349?transport=tcp,turns:turn.cloudflare.com:443?transport=tcp");
    private final String tokenId, secret;
    final List<String> urls;

    private IceServerProvider(String tokenId,String secret,List<String> urls) {
        this.tokenId=tokenId;
        this.secret=secret;
        this.urls=urls;
    }

    static List<String> addresses(String csv) {
        var result=new ArrayList<String>();
        for (String entry:csv.split(",")) {
            String url=entry.strip();
            if (result.size()>=12 || url.length()>255 ||
                    !url.matches("(?:stun|turn|turns):(?:[A-Za-z0-9.-]+|\\[[a-fA-F0-9:]+])(?::[0-9]{1,5})?(?:\\?transport=(?:udp|tcp))?"))
                continue;
            try {
                var parsed=URI.create("ice://"+url.substring(url.indexOf(':')+1));
                if (parsed.getHost()==null || parsed.getPort()>65535 || parsed.getPort()==0 ||
                        url.startsWith("stun:") && parsed.getRawQuery()!=null ||
                        url.startsWith("turns:") && url.endsWith("=udp")) continue;
                if (!result.contains(url)) result.add(url);
            } catch (IllegalArgumentException ignored) {}
        }
        return List.copyOf(result);
    }

    static IceServerProvider create(Properties p) {
        String key=StageServices.value(p,"turnTokenId"), token=StageServices.value(p,"turnApiToken");
        if (!key.isBlank() || !token.isBlank())
            return key.matches("[a-zA-Z0-9_-]{8,128}") && token.matches("[a-zA-Z0-9._~+/-]{12,2048}={0,2}") ?
                    new IceServerProvider(key,token,CLOUD) : null;
        String secret=StageServices.value(p,"turn.secret");
        var urls=addresses(StageServices.value(p,"turn.urls"));
        return secret.length()>=16 && urls.stream().anyMatch(u->u.startsWith("turn")) ?
                new IceServerProvider("",secret,urls) : null;
    }

    String issue(UUID player,long timestamp) throws IOException, GeneralSecurityException {
        if (!tokenId.isEmpty()) return cloud();
        String username=(timestamp+TTL)+":"+player;
        Mac mac=Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8),"HmacSHA1"));
        String password=Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(UTF_8)));
        return JSON.toJson(new Grant(urls,username,password));
    }

    private String cloud() throws IOException {
        URI uri=URI.create("https://rtc.live.cloudflare.com/v1/turn/keys/"+tokenId+"/credentials/generate-ice-servers");
        var conn=(HttpURLConnection)uri.toURL().openConnection();
        try {
            conn.setConnectTimeout(2500); conn.setReadTimeout(3500);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization","Bearer "+secret);
            conn.setRequestProperty("Content-Type","application/json");
            conn.setDoOutput(true);
            try (var stream=conn.getOutputStream()) { stream.write(("{\"ttl\":"+TTL+"}").getBytes(UTF_8)); }
            if (conn.getResponseCode()!=200) throw new IOException();
            try (var in=conn.getInputStream()) {
                byte[] data=in.readNBytes(16385);
                if (data.length>16384) throw new IOException();
                return cloudReply(new String(data,UTF_8));
            }
        } finally { conn.disconnect(); }
    }

    static String cloudReply(String response) throws IOException {
        var servers=JsonParser.parseString(response).getAsJsonObject().getAsJsonArray("iceServers");
        var out=new ArrayList<String>();
        String user="",password="";
        for (var raw:servers) {
            var server=raw.getAsJsonObject();
            for (var entry:server.getAsJsonArray("urls")) {
                String address=entry.getAsString();
                if (!CLOUD.contains(address)) continue;
                if (address.startsWith("turn")) {
                    user=server.get("username").getAsString();
                    password=server.get("credential").getAsString();
                }
                out.add(address);
            }
        }
        if (user.isEmpty() || password.isEmpty()) throw new IOException();
        return JSON.toJson(new Grant(out,user,password));
    }

    private record Grant(List<String> urls,String username,String credential) {}

    static List<Map<String,String>> decode(String value,List<String> allowed) {
        if (value.length()>6144) return List.of();
        try {
            var grant=JSON.fromJson(value,Grant.class);
            if (grant.urls.size()>12 || grant.username.isBlank() || grant.username.length()>512 ||
                    grant.credential.isBlank() || grant.credential.length()>512) return List.of();
            var result=new ArrayList<Map<String,String>>();
            for (String url:grant.urls) {
                if (!allowed.contains(url)) return List.of();
                if (url.startsWith("stun:")) result.add(Map.of("urls",url));
                else result.add(Map.of("urls",url,"username",grant.username,"credential",grant.credential));
            }
            return List.copyOf(result);
        } catch (RuntimeException invalid) { return List.of(); }
    }

    void request(UUID player,Consumer<String> response) {
        StageServices services=StageServices.get();
        StageServices.IO.execute(()->{
            String reply;
            try { reply=issue(player,Instant.now().getEpochSecond()); }
            catch (IOException | GeneralSecurityException | RuntimeException unavailable) { reply=""; }
            String result=reply;
            if (StageServices.get()==services)
                services.main.execute(()->{ if (StageServices.get()==services) response.accept(result); });
        });
    }
}
