package com.example.stagelink;

import com.example.MiningQwQMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Optional operators' settings. Never serialized into the world or a client config. */
final class StageServices {
    static final Executor IO = Executors.newVirtualThreadPerTaskExecutor();
    private static volatile StageServices current;
    final Executor main;
    volatile BroadcastRelayProvider relay;
    volatile IceServerProvider ice;
    volatile AssetStorageProvider storage;
    final RelayBudget music, voice;

    private StageServices(Executor main, Properties p) {
        this.main = main;
        relay = BroadcastRelayProvider.create(p);
        ice = IceServerProvider.create(p);
        storage = AssetStorageProvider.create(p);
        music = new RelayBudget(p,false);
        voice = new RelayBudget(p,true);
    }

    static StageServices get() { return current; }

    static java.nio.file.Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("miningqwq/stagelink-server.properties");
    }

    static synchronized void start(Executor main) {
        var props = new Properties();
        var file = file();
        if (Files.isRegularFile(file)) {
            try (var in = Files.newBufferedReader(file)) { props.load(in); }
            catch (IOException | IllegalArgumentException ex) {
                props.clear();
                MiningQwQMod.LOGGER.warn("[StageLink] 无法读取服务端联机设置，保留好友直连");
            }
        }
        current = new StageServices(main,props);
        if (current.storage == null && props.containsKey("s3.endpoint"))
            MiningQwQMod.LOGGER.warn("[StageLink] 对象存储设置无效，保留直连传歌");
        if (current.ice == null && (props.containsKey("turnTokenId") || props.containsKey("turn.urls")))
            MiningQwQMod.LOGGER.warn("[StageLink] 中继配置无效，保留原有网络设置");
        if (current.relay == null && props.containsKey("relay.baseUrl"))
            MiningQwQMod.LOGGER.warn("[StageLink] 转播地址、认证或人数无效，已关闭转播");
    }

    static synchronized void stop() { current = null; }

    static String value(Properties source, String key) {
        return source.getProperty(key,"").strip();
    }

    /** HTTP is restricted to a colocated service. No embedded credentials, fragments or query templates. */
    static URI endpoint(String value) {
        URI uri = URI.create(value.replaceFirst("/+$",""));
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null ||
                uri.getRawFragment() != null || uri.getPort() > 65535 || uri.getPort()==0 ||
                !uri.normalize().equals(uri) || !uri.getRawPath().matches("(/[A-Za-z0-9_.-]+)*")
                || java.util.Arrays.stream(uri.getRawPath().split("/")).anyMatch(s->s.equals("..") || s.equals(".")) ||
                !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())))
            throw new IllegalArgumentException();
        return uri;
    }
}
