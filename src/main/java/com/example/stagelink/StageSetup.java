package com.example.stagelink;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Integrated host only. No packet accepts credentials, paths or endpoint changes.
 * Replacing one provider never resets transfer budgets or other providers.
 */
public final class StageSetup {
    private StageSetup() {}

    public enum Slot {
        STORAGE("s3.endpoint","s3.bucket","s3.accessKeyId","s3.secretAccessKey","s3.region",
                "s3.publicBaseUrl","s3.maxObjectMb","s3.checksum"),
        ICE("turnTokenId","turnApiToken","turn.urls","turn.secret"),
        RELAY("relay.baseUrl","relay.capacity","relay.bearer","relay.user","relay.password");

        private final Set<String> keys;
        Slot(String... keys) { this.keys = Set.of(keys); }

        boolean valid(Properties config) {
            return switch (this) {
                case STORAGE -> AssetStorageProvider.create(config) != null;
                case ICE -> IceServerProvider.create(config) != null;
                case RELAY -> BroadcastRelayProvider.create(config) != null;
            };
        }
    }

    /** Pure local preflight. No I/O and no credentials retained by a failed check. */
    public static boolean accepts(Slot slot,Map<String,String> fields) {
        if (fields.isEmpty()) return false;
        try { validated(slot,fields); return true; }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static Properties validated(Slot slot,Map<String,String> fields) {
        var added = new Properties();
        for (var entry : fields.entrySet()) {
            String field = entry.getKey(), value = entry.getValue().strip();
            if (!slot.keys.contains(field) || value.length()>2048 || value.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException();
            if (!value.isEmpty()) added.setProperty(field,value);
        }
        if (!fields.isEmpty() && !slot.valid(added)) throw new IllegalArgumentException();
        return added;
    }

    private static final AtomicBoolean busy = new AtomicBoolean();

    /** Called only by the local screen, on an explicit confirmation. Never return saved secrets to the UI. */
    public static CompletableFuture<String> update(Slot slot, Map<String,String> fields) {
        var service = StageServices.get();
        if (service == null) return CompletableFuture.completedFuture("请在本机创建的世界中设置");
        if (!busy.compareAndSet(false,true)) return CompletableFuture.completedFuture("正在保存，请稍候");
        var config = Map.copyOf(fields);
        return CompletableFuture.supplyAsync(() -> {
            try {
                var file = StageServices.file();
                var previous = load(file);
                var result = merged(previous,slot,config);
                var props = parse(result);
                synchronized (StageServices.class) {
                    if (service != StageServices.get()) return "世界已切换，未保存";
                    persist(file,previous,result);
                }
                service.main.execute(() -> {
                    if (StageServices.get()!=service) return;
                    switch (slot) {
                        case STORAGE -> service.storage = AssetStorageProvider.create(props);
                        case ICE -> service.ice = IceServerProvider.create(props);
                        case RELAY -> service.relay = BroadcastRelayProvider.create(props);
                    }
                    StageDirectory.refreshServices(slot);
                });
                return config.isEmpty() ? "已关闭该服务，其他服务不变" : "已保存，新连接可用";
            } catch (IllegalArgumentException invalid) {
                return switch (slot) {
                    case STORAGE -> "请检查 HTTPS 地址、桶名、凭据与容量";
                    case ICE -> "请检查令牌，或中继地址和至少 16 位密钥";
                    case RELAY -> "请检查 HTTPS 地址、认证和人数（9–100）";
                };
            } catch (IOException | RuntimeException failed) {
                return "文件不可写或已变动，请检查服务端配置";
            } finally { busy.set(false); }
        },StageServices.IO);
    }

    static String load(Path file) throws IOException {
        if (!Files.exists(file,LinkOption.NOFOLLOW_LINKS)) return "";
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>65_536) throw new IOException();
        return Files.readString(file,StandardCharsets.UTF_8);
    }

    static void persist(Path file, String previous, String result) throws IOException {
        var folder = file.getParent();
        Files.createDirectories(folder);
        var temp = Files.createTempFile(folder,".stagelink-",".tmp");
        try {
            Files.writeString(temp,result,StandardCharsets.UTF_8);
            if (!previous.equals(load(file))) throw new IOException();
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    private static Properties parse(String text) throws IOException {
        var values = new Properties();
        values.load(new StringReader(text));
        return values;
    }

    /** Preserve unrelated assignments, comments, line endings, continuations and manual settings. */
    static String merged(String previous, Slot slot, Map<String,String> fields) throws IOException {
        var added=validated(slot,fields);
        var expected = parse(previous);
        slot.keys.forEach(expected::remove);
        expected.putAll(added);

        var result = new StringBuilder();
        var logical = new StringBuilder();
        for (String line : previous.split("(?<=\n)",-1)) {
            boolean comment = logical.isEmpty() && (line.stripLeading().startsWith("#") || line.stripLeading().startsWith("!"));
            logical.append(line);
            String content = line.replaceFirst("[\\r\\n]+$","");
            int n = content.length();
            while (n>0 && content.charAt(n-1)=='\\') n--;
            if (!comment && (content.length()-n)%2!=0) continue;
            var assignment = parse(logical.toString());
            if (Collections.disjoint(assignment.keySet(),slot.keys)) result.append(logical);
            logical.setLength(0);
        }
        if (!logical.isEmpty()) throw new IOException();
        if (!added.isEmpty()) {
            if (!result.isEmpty() && result.charAt(result.length()-1)!='\n') result.append('\n');
            var writer = new StringWriter();
            added.store(writer,null);
            String text = writer.toString();
            result.append(text.substring(text.indexOf('\n')+1));
        }
        String after = result.toString();
        if (after.getBytes(StandardCharsets.UTF_8).length>65_536 || !parse(after).equals(expected)) throw new IOException();
        return after;
    }
}
