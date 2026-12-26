package qa.stagelink;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;
import net.fabricmc.api.ClientModInitializer;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.security.SecureRandom;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Test-only mod. This page never joins the user's interactive browser. */
public final class Probe implements ClientModInitializer {
    private final Path dir = Path.of(System.getProperty("probe.dir"));
    private final String role = System.getProperty("probe.role");
    private HttpServer server;
    private String host;
    private RinkuBrowser browser;
    private int ticks;
    private int blocks;
    private long firstBlock;
    private long maxGap;
    private long lastBlock;

    @Override
    public void onInitializeClient() {
        try {
            String api = "net.fabricmc.fabric.api.";
            String events = api + "client.event.lifecycle.v1.ClientTickEvents";
            Object event = Class.forName(events).getField("END_CLIENT_TICK").get(null);
            Class<?> callback = Class.forName(events + "$EndTick");
            Object listener = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{callback},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StageLink QA";
                        default -> { tick(args[0]); yield null; }
                    });
            Class.forName(api + "event.Event").getMethod("register", Object.class).invoke(event, listener);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void tick(Object client) throws Exception {
        if (++ticks < 60) return;
        if (Files.exists(dir.resolve("stop"))) {
            ticks = Integer.MIN_VALUE;
            if (browser != null) browser.close(true);
            if (server != null) server.stop(0);
            client.getClass().getMethod(System.getProperty("probe.stop")).invoke(client);
            return;
        }
        if (browser != null || !Rinku.isInitialized()) return;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        host = "127.0.0.1:" + server.getAddress().getPort();
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String base = "/" + HexFormat.of().formatHex(secret) + "/";
        server.createContext(base, exchange -> {
            try (exchange) {
                if (!host.equals(exchange.getRequestHeaders().getFirst("Host"))) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                String route = exchange.getRequestURI().getRawPath().substring(base.length());
                handle(exchange, route);
            }
        });
        server.start();
        browser = Rinku.createBrowser("http://" + host + base, false, 640, 360);
        browser.useBrowserControls(false);
        browser.setWindowlessFrameRate(30);
        browser.setFocus(true);
        System.out.println("[SL-QA] browser created");
    }

    private void handle(HttpExchange ex, String route) throws IOException {
        boolean sender = role.equals("a");
        String type = "application/octet-stream";
        byte[] data;
        if ("GET".equals(ex.getRequestMethod())) {
            if (route.isEmpty()) {
                type = "text/html";
                data = ("<!doctype html><body id='" + role + "'><script src='probe.js'></script>").getBytes(UTF_8);
            } else if (route.equals("probe.js") || route.equals("meter.js")) {
                type = "text/javascript";
                try (var resource = Probe.class.getResourceAsStream("/" + route)) {
                    data = resource.readAllBytes();
                }
            } else if (sender && route.equals("tone.wav")) {
                data = Files.readAllBytes(dir.resolve(route));
            } else if (route.equals(sender ? "answer" : "offer")) {
                if (!Files.exists(dir.resolve(route))) {
                    ex.sendResponseHeaders(204, -1);
                    return;
                }
                data = Files.readAllBytes(dir.resolve(route));
            } else {
                ex.sendResponseHeaders(404, -1);
                return;
            }
        } else if ("POST".equals(ex.getRequestMethod())
                && ("http://" + host).equals(ex.getRequestHeaders().getFirst("Origin"))) {
            boolean file = !sender && route.equals("received.wav");
            boolean pcm = route.equals("pcm");
            if (!file && !pcm && !route.equals("result") && !route.equals(sender ? "offer" : "answer")) {
                ex.sendResponseHeaders(403, -1);
                return;
            }
            int limit = file ? 4 << 20 : pcm ? 3840 : 16384;
            byte[] bytes = ex.getRequestBody().readNBytes(limit + 1);
            if (bytes.length > limit) {
                ex.sendResponseHeaders(413, -1);
                return;
            }
            String name = file || pcm || route.equals("result") ? role + "-" + route : route;
            if (pcm) {
                if (bytes.length != 3840 || blocks >= 150) {
                    ex.sendResponseHeaders(400, -1);
                    return;
                }
                long now = System.nanoTime();
                if (blocks == 0) firstBlock = now;
                else maxGap = Math.max(maxGap, now - lastBlock);
                lastBlock = now;
                Files.write(dir.resolve(name), bytes, java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
                String timing = (++blocks) + "," + (now - firstBlock)/1000000 + "," + maxGap/1000000;
                byte[] ack = timing.getBytes(UTF_8);
                ex.sendResponseHeaders(200, ack.length);
                ex.getResponseBody().write(ack);
                return;
            }
            Path part = dir.resolve(name + ".part");
            Files.write(part, bytes);
            if (file) {
                try {
                    data = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(part))).getBytes(UTF_8);
                    String expected = ex.getRequestHeaders().getFirst("X-File-Hash");
                    if (!new String(data, UTF_8).equals(expected)) {
                        Files.delete(part);
                        ex.sendResponseHeaders(422, -1);
                        return;
                    }
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                }
            } else {
                data = new byte[0];
            }
            Files.move(part, dir.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            System.out.println("[SL-QA] " + name + " " + bytes.length);
        } else {
            ex.sendResponseHeaders(403, -1);
            return;
        }
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; media-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'");
        ex.sendResponseHeaders(200, data.length);
        ex.getResponseBody().write(data);
    }
}
