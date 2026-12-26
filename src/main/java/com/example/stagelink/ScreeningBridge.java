package com.example.stagelink;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * One random origin per endpoint. Only a host page opened by the local operator may
 * ask the system for a capture source. Neither side accepts arbitrary file names or URLs.
 */
final class ScreeningBridge implements AutoCloseable {
    private static final ExecutorService WORK = Executors.newVirtualThreadPerTaskExecutor();
    private static final Gson JSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX = 16384;
    private static final Set<String> PUBLIC = Set.of("link.js", "screen.css", "viewer.js",
            "host.js", "cue.js", "stereo.js", "probe.js", "probe.html", "host-screening.html", "viewer-screening.html");
    record Event(String type, String id, String body) {}
    private final ArrayBlockingQueue<Event> toPage = new ArrayBlockingQueue<>(64);
    private final ArrayBlockingQueue<Event> toGame = new ArrayBlockingQueue<>(64);
    private final java.util.concurrent.atomic.AtomicBoolean wakeQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile Runnable onSignal;
    private final HttpServer http;
    private final String authority;
    private final String base;
    private final int quality;
    private final boolean host, relay, sound, probe;
    private final CountDownLatch permission;
    private boolean waiting;
    volatile ScreeningAudio audio;
    volatile long pageRequestNs;
    long grantedNs;
    final long started = System.nanoTime();
    volatile long lastRequest;
    // Local monotonic observation. A compositor callback is distinct from a connected
    // transport or a CEF texture, either of which can still contain a blank page.
    volatile long firstVideoFrameNs;
    volatile long videoOfferNs, videoTrackNs;
    long videoSentNs, videoAnswerNs, refreshNs;
    final Screening.Refresh refresh=new Screening.Refresh();
    long resubscribeNs;
    private int replacements;
    private volatile String picture="v";
    private String standby, standbyId;
    private long standbyUntil;
    private final ScreeningPaint paints=new ScreeningPaint();
    private boolean viewerConfigured;
    volatile long viewPaintNs;
    long worldFrameNs;
    private final java.util.function.Consumer<org.cef.browser.CefPaintEvent> firstPaint=
            event->paints.painted(event.getPopup(),System.nanoTime());
    private final java.util.function.LongConsumer handoff=paint->{
        viewPaintNs=paint;
        de.keksuccino.rinku.RinkuRenderCoordinator.pumpOnRenderThread();
        worldFrameNs=System.nanoTime();
    };
    final ScreeningPump startup = new ScreeningPump();
    volatile String phase = "加载放映组件";
    volatile boolean closed;
    RinkuBrowser browser;

    static ScreeningBridge host(boolean relay) throws IOException {
        return new ScreeningBridge(2,true,relay,true,false);
    }

    static ScreeningBridge testNetwork() throws IOException {
        var bridge=new ScreeningBridge(0,false,false,false,true);
        bridge.loadPage();
        return bridge;
    }

    static ScreeningBridge receiver(int quality,boolean relay,boolean sound) throws IOException {
        return new ScreeningBridge(quality,false,relay,sound,false);
    }

    private ScreeningBridge(int quality,boolean host,boolean relay,boolean sound,boolean probe) throws IOException {
        this.probe = probe;
        this.relay = relay;
        this.sound = sound;
        this.host = host;
        this.quality = quality;
        permission = new CountDownLatch(host || probe ? 0 : 1);
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        base = "/" + HexFormat.of().formatHex(secret) + "/";
        http = HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        authority = "127.0.0.1:" + http.getAddress().getPort();
        http.createContext(base,this::serve);
        http.setExecutor(WORK);
        http.start();
    }

    // Loading a local page is distinct from authorizing a seat. The viewer has
    // no ICE configuration, event stream, capture permission or audio patch yet.
    void loadPage() throws IOException {
        if (host || closed || browser!=null) throw new IllegalStateException("Unexpected browser load");
        int width = quality == 0 ? 160 : quality == 1 ? 848 : quality == 2 ? 1280 : 1920;
        width = Math.min(width, com.example.client.ClientPerformanceConfig.mode().browserWidth());
        try {
            if (!Rinku.isInitialized()) throw new IllegalStateException("Browser not ready");
            browser = Rinku.createBrowser(page().toString(),false,width,width*9/16);
            browser.useBrowserControls(false);
            if (probe) browser.setWindowlessFrameRate(5);
            else {
                if (quality>0) browser.addOnPaintListener(firstPaint);
                startPresentation();
            }
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw new IOException("无法启动放映组件");
        }
    }

    boolean matches(int choice,boolean useRelay,boolean withSound) {
        return !closed && permission.getCount()!=0 && choice==quality && relay==useRelay && sound==withSound;
    }

    void grant(Screening.Patch patch,boolean follow,boolean monitor) {
        if (closed || permission.getCount()==0) throw new IllegalStateException("Unexpected seat grant");
        waiting=follow;
        var channel=new ScreeningAudio(patch);
        channel.hold(follow);
        if (!monitor) channel.disableMonitor();
        audio=channel;
        grantedNs=System.nanoTime();
        permission.countDown();
    }

    // Rinku normally requests one UI pump per rendered Minecraft frame. During
    // a cold join a slow game frame can starve CEF's initial off-screen paints.
    // The bundled JCEF coalesces requests on its lifecycle executor on Windows
    // and Linux. macOS requires the main thread. No GPU or browser operations
    // are performed by this worker.
    void startPresentation() {
        if (closed || probe || host || browser==null || !(org.cef.OS.isWindows() || org.cef.OS.isLinux())
                || !Boolean.parseBoolean(System.getProperty("jcef.external_message_pump","true"))) return;
        var app=Rinku.getApp();
        if (app!=null) startup.start(WORK,app.getHandle()::N_DoMessageLoopWork);
    }

    // createImmediately() may return before the native browser exists. JCEF
    // ignores the initial frame-rate call in that case. The page cannot fetch
    // its config until navigation has started and the native view is available.
    void configureViewer() {
        if (viewerConfigured || lastRequest==0 || browser==null || closed) return;
        browser.setWindowlessFrameRate(quality == 0 ? 5 : quality == 1 ? 15 : quality == 4 ? 60 : 30);
        browser.setWindowVisibility(true);
        viewerConfigured=true;
    }

    // WebRTC can submit a decoded video frame while CEF still has a clean, black
    // off-screen surface. Invalidate once per newly playing track, on the client thread.
    void presentVideo() {
        if (browser==null || closed || !paints.requestRepaint()) return;
        viewPaintNs=worldFrameNs=0;
        browser.invalidate(org.cef.browser.CefPaintElementType.PET_VIEW);
    }

    // An OSR paint may still be in Rinku's render-thread mailbox. Show the
    // live texture for that handoff before copying anything to GPU history.
    boolean canCaptureHistory() {
        if (browser==null || closed) return false;
        // The notification can also land after the last tick but before
        // world extraction. Drain the mailbox once, before any tile draws.
        presentVideo();
        return paints.historyReady(handoff);
    }

    void beforeTiles() {
        if (!closed && browser!=null) paints.beforeTiles(handoff);
    }

    URI page() { return URI.create("http://"+authority+base); }

    boolean currentVideo(String id) { return !id.isEmpty() && picture.equals(id); }
    boolean awaitingReplacement() { return resubscribeNs!=0 && worldFrameNs==0; }

    // HTTP events from the previous MediaStream can be in flight when the
    // player resumes. Keep frame submission and the reset in the same order.
    synchronized String video(boolean enabled, boolean localOnly) {
        if (closed || permission.getCount()!=0 || !relay || host || quality<=0) return null;
        String id="v"+(replacements+1);
        refresh.reset();
        String draft=standby;
        standby=null;
        standbyId=null;
        if (!enabled) {
            picture="";
            if (localOnly) {
                standbyId=id;
                standbyUntil=System.nanoTime()+2_000_000_000L;
            }
            if (!toPage.offer(new Event("video",localOnly?id:"","0"))) close();
            return null;
        }
        ++replacements;
        picture=id;
        paints.reset();
        videoOfferNs=videoSentNs=videoAnswerNs=videoTrackNs=refreshNs=0;
        firstVideoFrameNs=viewPaintNs=worldFrameNs=0;
        resubscribeNs=System.nanoTime();
        // Check the player's current policy on the game thread. The browser
        // also renewed local ICE settings before depositing the draft. Never
        // wait for disk, HTTP or a CEF callback on this thread.
        boolean claim=localOnly && draft!=null && resubscribeNs-standbyUntil<0;
        if (!toPage.offer(new Event("video",id,claim?"claimed":"1"))) {
            close();
            return null;
        }
        if (claim) videoOfferNs=resubscribeNs;
        return claim?draft:null;
    }

    // Only one local, bounded offer. Do not put this on the outbound queue.
    private synchronized void standby(Event event) {
        if (!closed && standby==null && event.id.equals(standbyId)
                && !event.body.isBlank() && event.body.getBytes(UTF_8).length<=MAX-2
                && System.nanoTime()-standbyUntil<0) {
            standby=event.body;
        }
    }

    private synchronized String picturePhase(String route) {
        int tag=route.indexOf("-v", "phase-".length());
        String id=tag<0?"v":route.substring(tag+1);
        if (tag>=0) route=route.substring(0,tag);
        if (!currentVideo(id)) return "";
        if (route.equals("phase-video") && videoTrackNs==0) videoTrackNs=System.nanoTime();
        if (route.equals("phase-frame") && firstVideoFrameNs==0) {
            firstVideoFrameNs=System.nanoTime();
            paints.submitted(firstVideoFrameNs);
            var wake=onSignal;
            if (wake!=null) wake.run();
        }
        return route;
    }

    // Legacy answers have no generation and must still reach the page, but
    // only a matching new subscription may advance a keyframe request.
    boolean relayAnswer(UUID id,String body) {
        boolean tagged=false;
        if (body.startsWith("v|")) {
            if (picture.isEmpty()) return false;
            try {
                var desc=JSON.fromJson(body.substring(2),BroadcastRelayProvider.Description.class);
                if (desc==null || !"answer".equals(desc.type()) || desc.sdp()==null ||
                        !desc.sdp().startsWith("v=0\r\n")) return false;
                if (desc.viewId()!=null && !picture.equals(desc.viewId())) return false;
                tagged=desc.viewId()!=null && videoAnswerNs==0 && resubscribeNs!=0;
            } catch (RuntimeException invalid) { return false; }
            if (videoAnswerNs==0) videoAnswerNs=System.nanoTime();
        }
        post("relay",id,body);
        return tagged && !closed;
    }

    void post(String type, UUID id, String body) {
        if (!closed && !toPage.offer(new Event(type,id.toString(),body))) close();
    }

    // During a slow world frame the client can process scheduled tasks before
    // the next 20 Hz tick. Wake only for negotiation. PCM, progress and the
    // presentation clock never schedule a task or send a packet from HTTP.
    void wakeOnSignal(Executor client, java.util.function.Consumer<ScreeningBridge> drain) {
        onSignal=()->{
            if (wakeQueued.compareAndSet(false,true)) client.execute(()->{
                wakeQueued.set(false);
                if (!closed) drain.accept(this);
            });
        };
    }

    Event next() { return toGame.poll(); }

    private void serve(HttpExchange ex) {
        try (ex) {
            String path = ex.getRequestURI().getRawPath();
            var headers = ex.getRequestHeaders();
            if (closed || !authority.equals(headers.getFirst("Host")) || !path.startsWith(base)) {
                ex.sendResponseHeaders(403,-1);
                return;
            }
            String route = path.substring(base.length());
            boolean get = "GET".equals(ex.getRequestMethod());
            var out = ex.getResponseHeaders();
            out.set("Cache-Control","no-store");
            out.set("Referrer-Policy","origin");
            out.set("X-Content-Type-Options","nosniff");
            out.set("Cross-Origin-Resource-Policy","same-origin");
            out.set("Content-Security-Policy","default-src 'none'; script-src 'self'; worker-src 'self'; "
                    +"style-src 'self'; media-src 'self' blob:; connect-src 'self'; img-src data:; "
                    +"base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
            if (!host) out.set("Permissions-Policy","camera=(), microphone=(), display-capture=()");
            String entry = probe ? "probe.html" : host ? "host-screening.html" : "viewer-screening.html";
            if (route.isEmpty()) route = entry;
            if (get && PUBLIC.contains(route) && (route.equals(entry) || route.equals("link.js") ||
                    (probe ? route.equals("probe.js") : route.equals("screen.css") ||
                    (host ? route.equals("host.js") || route.equals("cue.js")
                            : route.equals("viewer.js") || route.equals("stereo.js"))))) {
                try (var resource = ScreeningBridge.class.getResourceAsStream("/com/example/screening/"+route)) {
                    if (resource == null) { ex.sendResponseHeaders(404,-1); return; }
                    respond(ex,route.endsWith(".html") ? "text/html" : route.endsWith(".css") ?
                            "text/css" : "text/javascript",resource.readAllBytes());
                }
                return;
            }
            if (!"1".equals(headers.getFirst("X-StageLink")) ||
                    !get && !("http://"+authority).equals(headers.getFirst("Origin"))) {
                phase = "本机来源校验失败";
                ex.sendResponseHeaders(403,-1);
                return;
            }
            if (get && route.equals("config")) {
                out.set("Connection","close");
                lastRequest=System.nanoTime();
                if (pageRequestNs==0) pageRequestNs=lastRequest;
                // Only this virtual HTTP worker waits. No ICE data may leave
                // Java, nor may a page signal or post PCM, before FILM_VIEW.
                if (!permission.await(3,TimeUnit.SECONDS)) {
                    respond(ex,"application/json",JSON.toJson(Map.of("pending",true)).getBytes(UTF_8));
                    return;
                }
            }
            if (closed || permission.getCount()!=0) {
                ex.sendResponseHeaders(403,-1);
                return;
            }
            if (get && route.startsWith("phase-")) {
                if (!host && !probe && quality>0 && (route.startsWith("phase-video") || route.startsWith("phase-frame")))
                    route=picturePhase(route);
                phase = switch (route) {
                    case "phase-offer" -> "正在协商音画格式";
                    case "phase-sound" -> "正在连接音轨";
                    case "phase-video" -> "正在连接视频轨";
                    case "phase-answer" -> "正在等待网络连通";
                    case "phase-connected" -> "已连通，等待首帧";
                    case "phase-frame" -> "视频首帧已解码";
                    case "phase-audio" -> "正在缓冲伴音";
                    case "phase-failed" -> "解码或直连失败";
                    default -> phase;
                };
                ex.sendResponseHeaders(204,-1);
                return;
            }
            if (get && route.equals("config")) {
                lastRequest = System.nanoTime();
                respond(ex,"application/json",JSON.toJson(Map.of("quality",quality,"ice",StagePeer.ice(),"waiting",waiting,"relay",relay,"sound",sound,"policy",StageNetwork.policy())).getBytes(UTF_8));
                return;
            }
            if (get && route.equals("events")) {
                lastRequest = System.nanoTime();
                var events = new ArrayList<Event>();
                var next = toPage.poll(1100,TimeUnit.MILLISECONDS);
                if (next != null) events.add(next);
                toPage.drainTo(events,15);
                // HttpServer can flush headers ahead of a short body. On a
                // reused loopback socket a delayed ACK then holds signalling
                // for a frame or more. Finish only the sparse control replies.
                // PCM, page notifications and idle polls keep their sockets.
                if (!events.isEmpty()) out.set("Connection","close");
                respond(ex,"application/json",JSON.toJson(events).getBytes(UTF_8));
                return;
            }
            if ("POST".equals(ex.getRequestMethod()) && (route.equals("event") || audio!=null && route.equals("pcm"))) {
                if (route.equals("pcm")) {
                    byte[] pcm = ex.getRequestBody().readNBytes(ScreeningAudio.BYTES+1);
                    if (pcm.length != ScreeningAudio.BYTES) { ex.sendResponseHeaders(400,-1); return; }
                    audio.receive(pcm);
                } else {
                    byte[] bytes = ex.getRequestBody().readNBytes(2 * MAX + 1);
                    if (bytes.length > 2 * MAX) { ex.sendResponseHeaders(413,-1); return; }
                    var event = JSON.fromJson(new String(bytes,UTF_8),Event.class);
                    if (!host && !probe && event!=null && "offer".equals(event.type)
                            && event.id!=null && currentVideo(event.id) && videoOfferNs==0) videoOfferNs=System.nanoTime();
                    if (event == null || event.type == null || !event.type.matches("[a-z-]{1,24}") ||
                            event.body == null || event.body.getBytes(UTF_8).length > MAX ||
                            event.id == null || event.id.length() > 36) {
                        ex.sendResponseHeaders(400,-1);
                        return;
                    }
                    if (event.type.equals("standby")) {
                        standby(event);
                        ex.sendResponseHeaders(204,-1);
                        return;
                    }
                    if (!toGame.offer(event)) {
                        ex.sendResponseHeaders(400,-1);
                        return;
                    }
                    var wake=onSignal;
                    if (wake!=null && (event.type.equals("offer") || event.type.equals("answer") ||
                            event.type.equals("connected") || event.type.equals(Screening.KEYFRAME))) wake.run();
                }
                ex.sendResponseHeaders(204,-1);
                return;
            }
            ex.sendResponseHeaders(404,-1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            // A tab can disappear during a long poll. The main-thread watchdog closes that endpoint.
        }
    }

    private static void respond(HttpExchange ex, String type, byte[] bytes) throws IOException {
        ex.getResponseHeaders().set("Content-Type",type+"; charset=utf-8");
        ex.sendResponseHeaders(200,bytes.length);
        ex.getResponseBody().write(bytes);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        synchronized (this) { standby=standbyId=null; }
        permission.countDown();
        onSignal = null;
        startup.stop();
        if (audio != null) audio.close();
        if (browser != null) {
            try { browser.removeOnPaintListener(firstPaint); } catch (RuntimeException ignored) {}
            com.example.client.BrowserRetirement.retire(browser,lastRequest!=0);
            browser = null;
        }
        toPage.clear();
        toGame.clear();
        WORK.execute(() -> http.stop(0));
    }
}
