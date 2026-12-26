package com.example.stagelink;

import com.example.client.ClientPerformanceConfig;
import de.keksuccino.rinku.RinkuBrowser;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.function.Consumer;

import static com.example.stagelink.StageSignal.Kind.*;

/** All game state lives on the client tick thread. Browsers never receive a world URL. */
public final class ScreeningClient {
    private final Consumer<StageSignal> network;
    private final Map<UUID, Screening.Notice> notices = new LinkedHashMap<>();
    private final Set<UUID> peers = new HashSet<>();
    private final Set<UUID> declined = new HashSet<>();
    private final Map<String,Integer> remembered = new HashMap<>();
    private ScreeningBridge source, viewer, preparing;
    private final Screening.VideoWait videoWait=new Screening.VideoWait();
    private Object world;
    private UUID pending, room, joining, watching, seat, prompt, recovery;
    private long joinStarted;
    private BlockPos desk;
    private Consumer<URI> launch;
    private Screening.Patch patch;
    private int ticks, quality = 2, wanted, retries, inactive, requestAt, retryAt;
    private boolean follow,hidden,frozen;
    private boolean broadcast, relayed;
    private int relayCapacity;
    public int relayCapacity() { return relayCapacity; }
    private boolean live, connected, paused, saving, monitor = true;
    private String route = "", status = "选择来源后再开始放映";

    ScreeningClient(Consumer<StageSignal> network) { this.network = network; }

    private void send(StageSignal.Kind kind, UUID id, String body) {
        network.accept(new StageSignal(kind,id,body));
    }

    private void note(String message) {
        status = message;
        var player = MinecraftClient.getInstance().player;
        if (player != null) player.sendMessage(Text.literal("StageLink · "+message),true);
    }

    public String status() {
        if (connected && hidden) return "放映已就绪  ·  等待演出";
        if (connected && videoWait.failed()) return "画面未恢复  ·  开关省流重试";
        if (connected && frozen) return "跟随演出  ·  定格";
        if (connected) return (wanted == 0 ? "只听空间音箱" : paused ? "画面已省流暂停"
                : viewer != null && viewer.worldFrameNs == 0 ? "已连通，等待首帧" : "正在放映")
                + (route.isBlank() ? "" : "  ·  "+route) + (patch != null && patch.speakers().isEmpty() ? "  ·  未连接音箱" : "");
        return viewer == null ? status : viewer.phase;
    }

    public boolean hosting(BlockPos pos) { return pos.equals(desk) && (pending != null || room != null); }
    public boolean watching() { return seat != null || joining != null; }
    public boolean watching(BlockPos pos) { return watching!=null && watching.equals(find(pos)); }
    public boolean audioOnly() { return watching() && wanted==0; }
    public boolean saving() { return saving; }
    public boolean hasSound() {
        var notice = notices.get(watching);
        return notice!=null && notice.sound();
    }
    public void toggleSaving() {
        if (!watching() || wanted==0) return;
        saving=!saving;
        // An explicit click should stop sending video immediately. Only
        // background distance and focus checks need the five-tick cadence.
        if (viewer!=null && connected) applySaving();
    }
    public int level() { return viewer == null ? 0 : viewer.audio.level; }

    public UUID find(BlockPos pos) {
        for (var entry : notices.entrySet()) if (pos.equals(entry.getValue().console())) return entry.getKey();
        return null;
    }

    public String describe(BlockPos pos) {
        var n = notices.get(find(pos));
        if (n == null) return "";
        return n.host()+"  ·  "+n.viewers()+" / "+n.cap()+" 人  ·  "+Screening.QUALITY[n.quality()];
    }

    public void host(BlockPos pos, int capacity) {
        requestHost(pos, capacity, uri -> Util.getOperatingSystem().open(uri));
    }

    private void requestHost(BlockPos pos, int capacity, Consumer<URI> open) {
        if (room != null || pending != null) return;
        launch = open;
        desk = pos.toImmutable();
        broadcast = capacity>Screening.CAPACITY && capacity<=relayCapacity;
        pending = UUID.randomUUID();
        requestAt = ticks;
        status = "正在申请放映权限…";
        send(FILM_OPEN,pending,Integer.toString(broadcast ? capacity : Math.clamp(capacity,1,Screening.CAPACITY)));
    }

    public void stop() {
        if (room != null) send(FILM_END,room,"");
        endSource();
        note("已停止放映");
    }

    private void endSource() {
        if (source != null) source.close();
        if (room != null) {
            notices.remove(room);
            if (room.equals(watching)) leave();
        }
        peers.clear();
        pending = room = null;
        source = null;
        live = follow = broadcast = false;
        monitor = true;
        desk = null;
        launch = null;
    }

    public void watch(BlockPos pos) {
        UUID key = find(pos);
        if (key != null) show(key);
    }
    void watchNearby() {
        var player = MinecraftClient.getInstance().player;
        if (player == null || notices.isEmpty()) { note("附近没有正在放映的舞台"); return; }
        var p = player.getBlockPos();
        prompt = notices.entrySet().stream().min(Comparator.comparingDouble(e ->
                p.getSquaredDistance(e.getValue().console()))).orElseThrow().getKey();
    }

    private void show(UUID key) {
        var n = notices.get(key);
        if (n == null) return;
        var client = MinecraftClient.getInstance();
        client.setScreen(new ScreeningInvite(n, Math.min(n.quality(),quality), key.equals(recovery), (choice,remember) -> {
            if (StageClient.screening() != this) return;
            answer(key,n,choice,remember);
        }));
    }

    void answer(UUID key, Screening.Notice offer, int choice, boolean remember) {
        if (!offer.sameOffer(notices.get(key))) return;
        if (choice < 0) {
            declined.add(key);
            remembered.remove(offer.trustKey());
            return;
        }
        if (choice > 4 || offer.choice(choice) != choice) return;
        // Switching seats closes the old one and forgets its opt-in. Save the
        // freshly confirmed choice afterwards, including for the same host.
        join(key,choice);
        if (remember) remembered.put(offer.trustKey(),choice);
        else remembered.remove(offer.trustKey());
    }

    int preferredQuality(Screening.Notice notice) {
        Integer preferred = remembered.get(notice.trustKey());
        if (preferred==null) return -1;
        int available = notice.choice(preferred);
        return available>preferred ? -1 : available;
    }

    private void join(UUID key,int choice) {
        if (choice < 0 || choice > 4 || !notices.containsKey(key)) return;
        leave();
        declined.remove(key);
        quality = choice;
        retries = 0;
        requestView(key,choice);
    }

    private void requestView(UUID id,int choice) {
        watching = joining = id;
        wanted = choice;
        joinStarted = System.nanoTime();
        status = "正在连接放映…";
        send(FILM_JOIN,id,Integer.toString(choice));
        // After consent, overlap local browser startup with the server round
        // trip. No viewer, media transport or speaker route exists until grant.
        var offer=notices.get(id);
        if (world!=null && choice>0 && offer!=null && offer.relay() && id.equals(joining)) {
            try {
                preparing=ScreeningBridge.receiver(choice,true,offer.sound());
                preparing.loadPage();
            } catch (IOException | LinkageError | RuntimeException unavailable) {
                cancelPreparation(); // The normal grant path may retry once.
            }
        }
    }

    private void cancelPreparation() {
        if (preparing!=null) preparing.close();
        preparing=null;
    }

    private void closeViewer() {
        cancelPreparation();
        if (viewer != null) {
            viewer.close();
            com.example.client.render.StagePresentationDelay.get().release();
        }
        viewer = null;
        seat = joining = null;
        patch = null;
        route = "";
        hidden = frozen = connected = paused = relayed = false;
        videoWait.reset();
        inactive = 0;
    }

    public void leave() {
        prompt = recovery = null;
        if (seat != null) send(FILM_DROP,seat,"");
        if (watching != null) {
            var n = notices.get(watching);
            if (n != null) remembered.remove(n.trustKey());
            declined.add(watching);
        }
        closeViewer();
        watching = null;
        saving = false;
        retryAt = 0;
        status = "已离开放映";
    }

    private void retry() {
        if (seat != null) send(FILM_DROP,seat,"");
        closeViewer();
        if (watching != null && notices.containsKey(watching) && retries++ < 1) {
            retryAt = ticks + 20;
            note("连接中断，正在重新连接放映");
        } else diagnose();
    }

    private void diagnose() {
        UUID key = watching;
        leave();
        // A host must be able to keep broadcasting even when local monitoring fails.
        if (key != null && room == null && notices.containsKey(key)) {
            prompt = recovery = key;
            note("同屏未连通，可以检测线路或降低画质重试");
        } else note("本机未接入放映，可用 /stagelink watch 重新加入");
    }

    void receive(StageSignal msg) {
        UUID id = msg.session();
        String text = msg.body();
        try {
            switch (msg.kind()) {
                case LINK_INFO -> {
                    var cap = Integer.parseInt(text.split("[|]",2)[0]);
                    relayCapacity = cap>Screening.CAPACITY && cap<=100 ? cap : 0;
                }
                case FILM_RELAY -> {
                    if (broadcast && id.equals(room) && source!=null) {
                        if (live && Screening.KEYFRAME.equals(text)) source.post(Screening.KEYFRAME,id,"");
                        else if (!live) source.post("relay",id,text);
                    }
                    if (relayed && id.equals(seat) && viewer!=null && viewer.relayAnswer(id,text)
                            && connected && !paused && !hidden && wanted>0 && viewer.firstVideoFrameNs==0
                            && viewer.refresh.lead(viewer.videoSentNs,viewer.videoAnswerNs))
                        refreshPicture();
                }
                case FILM_GRANTED -> {
                    if (!id.equals(pending) || launch == null) return;
                    var f = text.split("\\|",2);
                    if (f.length!=2 || Long.parseLong(f[1])!=desk.asLong()) return;
                    room = UUID.fromString(f[0]);
                    pending = null;
                    source = ScreeningBridge.host(broadcast);
                    launch.accept(source.page());
                    status = "请在本机放映页选择要分享的画面";
                }
                case FILM_INVITE -> {
                    var notice = Screening.Notice.read(text);
                    if (notices.size() >= 16 && !notices.containsKey(id)) return;
                    var previous = notices.get(id);
                    if (previous != null && !previous.sameOffer(notice)) {
                        // A live room may refresh its headcount, but changing the host,
                        // route or device requires a new decision even during a retry.
                        if (id.equals(watching)) leave();
                        notices.put(id,notice);
                        return;
                    }
                    notices.put(id,notice);
                    if (previous != null || watching != null || declined.contains(id)) return;
                    if (id.equals(room) && live) {
                        saving = false;
                        requestView(id,notice.quality());
                    } else if (room == null && pending == null) {
                        int choice = preferredQuality(notice);
                        if (choice < 0) prompt = id;
                        else join(id,choice);
                    }
                }
                case FILM_PEER -> {
                    if (broadcast || !live || source == null || peers.size() >= Screening.CAPACITY + 1) return;
                    var f = text.split("\\|",2);
                    if (f.length==2 && f[0].equals(room.toString()) && Screening.quality(f[1])>=0 && peers.add(id))
                        source.post("peer",id,f[1]);
                }
                case FILM_VIEW -> {
                    var f = text.split("\\|",3);
                    if (f.length!=3 || joining == null || !f[0].equals(joining.toString()) || seat != null) return;
                    var n = notices.get(joining);
                    var data = Screening.Patch.read(f[2]);
                    boolean waiting=f[1].matches("[0-4]t");
                    int actual = Screening.quality(waiting ? f[1].substring(0,1) : f[1]);
                    if (actual<0 || actual>wanted || n==null || !data.console().equals(n.console())) return;
                    joining = null;
                    seat = id;
                    patch = data;
                    wanted = actual;
                    relayed = n.relay();
                    if (preparing!=null && preparing.matches(wanted,relayed,n.sound())) {
                        viewer=preparing;
                        preparing=null;
                    } else {
                        cancelPreparation();
                        viewer=ScreeningBridge.receiver(wanted,relayed,n.sound());
                        viewer.loadPage();
                    }
                    var client=MinecraftClient.getInstance();
                    viewer.wakeOnSignal(client::execute,bridge->{
                        if (bridge!=viewer || StageClient.screening()!=this || client.world!=world
                                || client.player==null || client.getNetworkHandler()==null) return;
                        viewerEvents();
                        if (bridge==viewer && !hidden && !paused && wanted>0) bridge.presentVideo();
                    });
                    hidden=waiting;
                    viewer.grant(patch,waiting,!watching.equals(room) || monitor);
                }
                case SHOW_FILM -> {
                    if (id.equals(room) && source!=null && follow) {
                        var f=text.split("\\|",-1);
                        if (f.length!=3 || !f[0].matches("play|hold|out")) return;
                        int at=Integer.parseInt(f[1]);
                        long time=Long.parseLong(f[2]);
                        if (at<0 || at>com.example.block.ShowTimeline.MAX_MS) return;
                        Long offset=StageClient.clockOffset();
                        long local=offset==null ? System.currentTimeMillis() : time+offset;
                        // A refreshed local offset is not a new cue. Use the server
                        // origin to tell periodic corrections apart from explicit seeks.
                        source.post("timeline",id,f[0]+"|"+at+"|"+local+"|"+(time-at));
                    } else if (id.equals(seat) && viewer!=null && text.matches("play|hold|out")) {
                        boolean wasHidden=hidden;
                        hidden=text.equals("out");
                        frozen=text.equals("hold");
                        if (wasHidden && !hidden && !paused && wanted>0) viewer.startPresentation();
                        viewer.audio.hold(hidden || frozen);
                    }
                }
                case FILM_PATCH -> {
                    if (!id.equals(seat) || viewer == null) return;
                    var data = Screening.Patch.read(text);
                    if (data.console().equals(patch.console())) {
                        patch = data;
                        viewer.audio.route(patch);
                    }
                }
                case FILM_RESTART -> {
                    if (!broadcast && peers.contains(id) && source!=null) source.post("restart",id,"");
                }
                case FILM_OFFER -> { if (!relayed && id.equals(seat) && viewer != null) viewer.post("offer",id,text); }
                case FILM_ANSWER -> { if (peers.contains(id) && source != null) source.post("answer",id,text); }
                case FILM_VIDEO -> { if (peers.contains(id) && source != null) source.post("video",id,text); }
                case FILM_DROP -> { if (peers.remove(id) && source != null) source.post("drop",id,""); }
                case FILM_LEFT -> {
                    if (!id.equals(seat)) return;
                    if ("network".equals(text)) retry();
                    else { closeViewer(); watching = null; note(text.isBlank() || text.length()>48 ? "已离开放映" : text); }
                }
                case FILM_END -> {
                    notices.remove(id);
                    declined.remove(id);
                    if (id.equals(prompt)) prompt = recovery = null;
                    if (id.equals(watching)) { closeViewer(); watching = null; retryAt = 0; note("放映结束"); }
                    if (id.equals(room)) { endSource(); note(text.isBlank() || text.length()>48 ? "本场放映已关闭" : text); }
                }
                case FILM_DENY -> {
                    if (id.equals(pending)) endSource();
                    else if (id.equals(joining)) leave();
                    else return;
                    note(text.length() <= 48 ? text : "无法参加本场放映");
                }
                default -> {}
            }
        } catch (IOException | LinkageError | RuntimeException failure) {
            if (msg.kind()==FILM_GRANTED) stop();
            else if (msg.kind()==FILM_VIEW) leave();
            note("放映组件未能启动，请检查浏览器或重新加入");
        }
    }

    void refresh(Map<BlockPos,BlockPos> boxes) {
        if (viewer != null) viewer.audio.refresh(boxes);
    }

    /** Called once per world frame, never per screen tile. */
    public RinkuBrowser beginWorldFrame() {
        if (viewer!=null) viewer.startup.rendered();
        return display();
    }

    public static void beforeTiles() {
        var client=StageClient.screening();
        if (client!=null && client.display()!=null && com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread())
            client.viewer.beforeTiles();
    }

    public RinkuBrowser display() {
        return viewer == null || !connected || paused || hidden || wanted == 0 ? null : viewer.browser;
    }

    public static boolean assigned(BlockPos origin) {
        var client = StageClient.screening();
        return client != null && client.patch != null && client.patch.screens().contains(origin);
    }

    public static RinkuBrowser display(BlockPos origin) {
        var client = StageClient.screening();
        if (client==null || client.patch==null || !client.patch.screens().contains(origin)) return null;
        // Rinku retains the last GPU texture when Chromium is hidden. The
        // renderer must not project a previous lease while a new one connects.
        // The transport, upload, audio and observation clocks keep running.
        return client.viewer!=null && client.viewer.awaitingReplacement() ? null : client.display();
    }

    public int fps() { return wanted == 4 ? 60 : wanted == 1 ? 15 : 30; }

    public int delayMs() { return viewer == null ? 0 : viewer.audio.delayMs(); }

    /** Keep rendering live until the browser has submitted video. A new CEF texture
     * alone can be the blank page, which should never seed the audio-delay ring. */
    public int historyDelayMs() {
        return viewer == null || !viewer.canCaptureHistory() ? 0 : viewer.audio.delayMs();
    }

    void clear() {
        closeViewer();
        endSource();
        notices.clear();
        remembered.clear();
        declined.clear();
        watching = prompt = recovery = null;
        saving = false;
        retryAt = 0;
        world = null;
    }

    private void sourceEvents() {
        ScreeningBridge.Event event;
        while (source != null && (event = source.next()) != null) {
            switch (event.type()) {
                case "monitor" -> { if (!live) monitor = !"0".equals(event.body()); }
                case "live" -> {
                    if (!live && event.body().matches("[1-4]t?s?")) {
                        follow = event.body().contains("t");
                        live = true;
                        send(FILM_LIVE,room,event.body());
                        status = "放映中";
                    }
                }
                case "offer", "drop" -> {
                    if (broadcast) {
                        if (event.type().equals("offer") && !live) send(FILM_RELAY,room,event.body());
                        else stop();
                        break;
                    }
                    var id = UUID.fromString(event.id());
                    if (peers.contains(id)) send(event.type().equals("offer") ? FILM_OFFER : FILM_DROP,id,event.body());
                }
                case "end" -> stop();
                default -> {}
            }
        }
    }

    private void viewerEvents() {
        ScreeningBridge.Event event;
        while (viewer != null && (event = viewer.next()) != null) {
            switch (event.type()) {
                case "answer" -> { if (!relayed) send(FILM_ANSWER,seat,event.body()); }
                case Screening.KEYFRAME -> {
                    if (relayed && !paused && wanted>0 && viewer.currentVideo(event.id())
                            && viewer.refresh.take(System.nanoTime(),true)) refreshPicture();
                }
                case "offer" -> {
                    boolean audio=event.id().equals("a");
                    if (relayed && (audio || !paused && wanted>0 && viewer.currentVideo(event.id())) && event.body().length()<=16382) {
                        if (!audio && viewer.videoSentNs==0) viewer.videoSentNs=System.nanoTime();
                        send(FILM_RELAY,seat,(audio?"a|":"v|")+event.body());
                    }
                }
                case "connected" -> {
                    connected = true;
                    retries = 0;
                    note(wanted == 0 ? "已接入放映伴音" : "已加入放映");
                }
                case "route" -> route = relayed ? "服主转播" : switch (event.body()) {
                    case "host" -> "本地直连";
                    case "ipv6" -> "IPv6 直连";
                    case "relay" -> "TURN 中继";
                    case "srflx", "prflx" -> "点对点直连";
                    default -> "";
                };
                case "restart" -> { if (connected && !relayed) send(FILM_RESTART,seat,""); }
                case "failed" -> retry();
                default -> {}
            }
        }
    }

    private static boolean stale(ScreeningBridge bridge,long now) {
        return bridge.closed || (bridge.lastRequest == 0 ? now-bridge.started > 30_000_000_000L
                : now-bridge.lastRequest > 8_000_000_000L);
    }

    void tick(MinecraftClient c) {
        if (world != null && world != c.world) {
            if (room != null) stop();
            if (seat != null) leave();
            clear();
        }
        world = c.world;
        ticks++;
        long now = System.nanoTime();
        if (pending != null && ticks-requestAt>160) { endSource(); note("放映申请超时"); }
        if (ticks>170 && prompt != null && c.currentScreen == null && c.getOverlay() == null) {
            var key = prompt;
            prompt = null;
            show(key);
            recovery = null;
        }
        if (ticks % 40 == 0) {
            if (room != null) send(FILM_PULSE,room,"");
            if (seat != null) send(FILM_PULSE,seat,"");
        }
        if (source != null) {
            try { sourceEvents(); } catch (IllegalArgumentException ex) { stop(); }
            if (source != null && stale(source,now)) { stop(); note("放映页已关闭或没有响应"); }
        }
        if (preparing!=null) preparing.configureViewer();
        if (joining != null && now-joinStarted > 8_000_000_000L) diagnose();
        if (retryAt > 0 && ticks >= retryAt) {
            retryAt = 0;
            if (notices.containsKey(watching)) requestView(watching,wanted);
        }
        if (viewer == null) return;
        viewer.configureViewer();
        viewerEvents();
        if (viewer == null) return;
        if (!connected && now-joinStarted > 8_000_000_000L) {
            diagnose();
            return;
        }
        if (stale(viewer,now)) {
            retry();
            return;
        }
        if (wanted == 0 || !connected) return;
        if (!paused && !hidden) {
            viewer.presentVideo();
            if (relayed && viewer.firstVideoFrameNs==0 && viewer.refresh.take(now,false)) refreshPicture();
        }
        if (relayed && videoWait.retry(now,!paused && !hidden,viewer.firstVideoFrameNs!=0)) {
            // The player is still listening. Keep the seat, PA and audio
            // decoder while canceling even a very late picture negotiation.
            picture(false);
            picture(true);
            viewer.startPresentation();
        }
        if (ticks%5 != 0) return;
        int distance = ClientPerformanceConfig.mode().webScreenRenderDistance();
        var pos = c.player.getBlockPos();
        boolean foreground = c.isWindowFocused() && patch.screens().stream()
                .anyMatch(screen -> pos.getSquaredDistance(screen) <= distance*distance);
        inactive = foreground ? 0 : Math.min(12,inactive+1);
        applySaving();
    }

    private void applySaving() {
        boolean pause = saving || inactive >= 12;
        if (paused != pause) {
            paused = pause;
            videoWait.reset();
            picture(!pause);
            if (viewer.browser!=null) {
                viewer.browser.setWindowlessFrameRate(pause ? 5 : fps());
                viewer.browser.setWindowVisibility(!pause);
            }
            if (pause) viewer.startup.stop();
            else viewer.startPresentation();
        }
    }

    private void refreshPicture() {
        if (viewer.refreshNs==0) viewer.refreshNs=System.nanoTime();
        send(FILM_RELAY,seat,Screening.KEYFRAME);
    }

    private void picture(boolean enabled) {
        String value=enabled?"1":"0";
        send(FILM_VIDEO,seat,value);
        if (relayed) {
            String prepared=viewer.video(enabled,StageNetwork.localIceOnly());
            if (prepared!=null) {
                viewer.videoSentNs=System.nanoTime();
                send(FILM_RELAY,seat,"v|"+prepared);
            }
        }
    }
}
