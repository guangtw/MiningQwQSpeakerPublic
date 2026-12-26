package com.example.stagelink;

import com.google.gson.Gson;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A short-lived, origin-isolated browser per transfer. No user page shares its address or permissions. */
final class StagePeer {
    private static final int BLOCK = 256 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ExecutorService WORK = Executors.newVirtualThreadPerTaskExecutor();
    final Asset asset;
    final MicPipe voice;
    final boolean game;
    private final ArrayBlockingQueue<byte[]> opus=new ArrayBlockingQueue<>(7);
    int nextFrame;
    long backupAt;
    final boolean sending;
    final long started = System.nanoTime();
    private final Consumer<String> signal;
    private final HttpServer http;
    private final String host;
    private RinkuBrowser browser;
    private volatile String remote;
    volatile String phase = "启动";
    volatile String route = "";
    volatile String error;
    volatile boolean finished;
    volatile long finishedAt;
    volatile long bytes;
    volatile long size;
    private Path part;
    private InputStream input;
    private OutputStream output;
    private volatile boolean closed;
    private volatile boolean navigated;
    private boolean signaled;

    StagePeer(Asset asset, boolean sending, Consumer<String> signal) throws IOException {
        this(asset,sending,signal,null);
    }

    StagePeer(Asset asset, boolean sending, Consumer<String> signal, MicPipe voice) throws IOException {
        this(asset,sending,signal,voice,false);
    }

    StagePeer(Asset asset, boolean sending, Consumer<String> signal, MicPipe voice,boolean game) throws IOException {
        this.game=game;
        this.voice=voice;
        this.asset = asset;
        this.sending = sending;
        this.signal = signal;
        if (!Rinku.isInitialized()) throw new IOException("浏览器组件未就绪");
        http = HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        host = "127.0.0.1:" + http.getAddress().getPort();
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String base = "/" + HexFormat.of().formatHex(secret) + "/";
        http.createContext(base, ex -> serve(ex,base));
        http.setExecutor(WORK);
        http.start();
        try {
            browser = Rinku.createBrowser("http://" + host + base,false,320,180);
            browser.useBrowserControls(false);
            browser.setWindowlessFrameRate(15);
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw new IOException("无法启动共听组件");
        }
    }

    void enqueue(byte[] data) {
        if (!opus.offer(data)) {
            opus.poll();
            opus.offer(data);
        }
    }

    byte[] encoded() { return opus.poll(); }

    void remote(String offer) { if (remote == null) {
        remote = offer;
        com.example.MiningQwQMod.LOGGER.debug("[StageLink] SDP in {} bytes",offer.length());
    } }

    private void serve(HttpExchange ex, String base) {
        try (ex) {
            if (closed) { ex.sendResponseHeaders(410,-1);return; }
            String path = ex.getRequestURI().getRawPath();
            if (!host.equals(ex.getRequestHeaders().getFirst("Host")) || !path.startsWith(base)) {
                ex.sendResponseHeaders(403,-1);
                return;
            }
            String route = path.substring(base.length());
            boolean page = route.isEmpty() || route.equals("link.js") || voice!=null && route.equals("audio.js");
            if ((!page && !"1".equals(ex.getRequestHeaders().getFirst("X-StageLink"))) ||
                    ("POST".equals(ex.getRequestMethod()) && !("http://"+host).equals(ex.getRequestHeaders().getFirst("Origin")))) {
                com.example.MiningQwQMod.LOGGER.warn("[StageLink] rejected bridge origin");
                ex.sendResponseHeaders(403,-1);
                return;
            }
            byte[] data;
            if (page && "GET".equals(ex.getRequestMethod())) {
                navigated=true;
                if (route.isEmpty()) data = "<!doctype html><script src='link.js'></script>".getBytes(UTF_8);
                else try (var js = StagePeer.class.getResourceAsStream("/com/example/" + (voice==null ? "stagelink.js" : route.equals("audio.js") ? "mic-processor.js" :
                        game ? "relay-voice.js" : "mic.js"))) {
                    data = Objects.requireNonNull(js).readAllBytes();
                }
            } else if (game && route.equals("opus")) {
                if (sending && "POST".equals(ex.getRequestMethod())) {
                    byte[] frame=ex.getRequestBody().readNBytes(RelayBudget.OPUS+1);
                    if (frame.length==0 || frame.length>RelayBudget.OPUS) throw new IOException();
                    enqueue(frame);
                    data=new byte[0];
                } else if (!sending && "GET".equals(ex.getRequestMethod())) {
                    try { data=opus.poll(80,TimeUnit.MILLISECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
                    if (data==null) data=new byte[0];
                } else throw new IOException();
            } else if (voice!=null && route.equals("pcm")) {
                if (sending && "GET".equals(ex.getRequestMethod())) data=voice.pull();
                else if (!sending && "POST".equals(ex.getRequestMethod())) {
                    data=ex.getRequestBody().readNBytes(1921);
                    if(data.length!=1920) throw new IOException();
                    voice.receive(data);
                    data=new byte[0];
                } else throw new IOException();
            } else {
                if (voice!=null && !Set.of("signal","state","config","error").contains(route)) throw new IOException();
                data = handle(route,ex);
            }
            if (closed) { ex.sendResponseHeaders(410,-1);return; }
            var headers = ex.getResponseHeaders();
            headers.set("Content-Type",page ? (route.isEmpty() ? "text/html" : "text/javascript") : "application/octet-stream");
            headers.set("Cache-Control","no-store");
            headers.set("Referrer-Policy","origin");
            headers.set("Content-Security-Policy","default-src 'none'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'");
            ex.sendResponseHeaders(200,data.length);
            ex.getResponseBody().write(data);
        } catch (Exception failure) {
            if (!finished && error == null) error = "文件读写或完整性校验失败";
        }
    }

    private synchronized byte[] handle(String route, HttpExchange ex) throws IOException {
        if (closed) throw new IOException();
        if ("GET".equals(ex.getRequestMethod())) {
            switch (route) {
                case "config" -> {
                    if (sending && voice==null && input == null) {
                        var path = AssetStore.forSharing(asset);
                        if (closed) throw new InterruptedIOException();
                        size = Files.size(path);
                        input = new BufferedInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS));
                    }
                    if (game) return new Gson().toJson(Map.of("send",sending)).getBytes(UTF_8);
                    return new Gson().toJson(Map.of("send",sending,"size",size,"ice",ice(),"policy",StageNetwork.policy())).getBytes(UTF_8);
                }
                case "signal" -> { return remote == null ? new byte[0] : remote.getBytes(UTF_8); }
                case "chunk" -> {
                    if (input == null || bytes >= size) throw new IOException();
                    byte[] block = input.readNBytes((int)Math.min(BLOCK,size-bytes));
                    if (block.length == 0) throw new EOFException();
                    bytes += block.length;
                    return block;
                }
                default -> throw new IOException();
            }
        }
        if (!"POST".equals(ex.getRequestMethod())) throw new IOException();
        int limit = route.equals("chunk") ? BLOCK : 16384;
        byte[] data = ex.getRequestBody().readNBytes(limit+1);
        if (closed || data.length > limit) throw new IOException();
        switch (route) {
            case "state" -> {
                String next = new String(data,UTF_8);
                if (next.matches("[a-z0-9-]{1,32}")) {
                    phase = next;
                    this.route = switch (next) {
                        case "host" -> "本地直连";
                        case "ipv6" -> "IPv6 直连";
                        case "srflx", "prflx" -> "公网直连";
                        case "relay" -> "TURN 中继";
                        default -> this.route;
                    };
                    com.example.MiningQwQMod.LOGGER.debug("[StageLink] {} {}",sending ? "send" : "receive",next);
                }
            }
            case "signal" -> {
                if (signaled) throw new IOException();
                signaled = true;
                com.example.MiningQwQMod.LOGGER.debug("[StageLink] SDP out {} bytes",data.length);
                signal.accept(new String(data,UTF_8));
            }
            case "size" -> {
                if (sending || part != null) throw new IOException();
                size = Long.parseLong(new String(data,UTF_8));
                if (size < 16 || size > Asset.LIMIT) throw new IOException();
                part = AssetStore.temp();
                output = new BufferedOutputStream(Files.newOutputStream(part));
            }
            case "chunk" -> {
                if (output == null || bytes + data.length > size || data.length == 0) throw new IOException();
                output.write(data);
                bytes += data.length;
                if (bytes == size) {
                    output.close();
                    output = null;
                    AssetStore.receive(part,asset,()->closed);
                    part = null;
                }
            }
            case "done" -> {
                if (part != null || bytes != size || size == 0) throw new IOException();
                finishedAt = System.nanoTime();
                finished = true;
            }
            case "error" -> error = game ? "低码率人声组件未就绪" : "直连失败，请检查 UDP、STUN 或中继配置";
            default -> throw new IOException();
        }
        return new byte[0];
    }

    // Operator-supplied, local-only ICE configuration. Never send credentials to the Minecraft server.
    static List<Map<String,String>> ice() throws IOException {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("miningqwq/stagelink.properties");
        if (!Files.isRegularFile(file)) return StageNetwork.ice();
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) { props.load(reader); }
        var result = new ArrayList<Map<String,String>>(StageNetwork.ice());
        for (String value : props.getProperty("ice","").split(",")) {
            String url = value.trim();
            if (result.size() >= 18 || !url.matches("(stun|turn|turns):[a-zA-Z0-9.:\\[\\]-]+(\\?transport=(udp|tcp))?")) continue;
            if (url.startsWith("stun:")) result.add(Map.of("urls",url));
            else result.add(Map.of("urls",url,"username",props.getProperty("username",""),
                    "credential",props.getProperty("credential","")));
        }
        return result;
    }

    void close() {
        if (closed) return;
        closed=true;
        if(voice!=null) voice.close();
        if (browser != null) {
            com.example.client.BrowserRetirement.retire(browser,navigated);
            browser = null;
        }
        WORK.execute(() -> {
            http.stop(0);
            synchronized (this) {
                try { if (input != null) input.close(); } catch (IOException ignored) {}
                try { if (output != null) output.close(); } catch (IOException ignored) {}
                try { if (part != null) Files.deleteIfExists(part); } catch (IOException ignored) {}
            }
        });
    }
}
