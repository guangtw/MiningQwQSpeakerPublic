package com.example.stagelink;

import com.example.audio.NeteaseMusicAPI;
import com.example.network.AddSongPacket;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static com.example.stagelink.StageSignal.Kind.*;

/** One client connection. The render thread owns all browser and session state. */
public final class StageClient {
    private static final UUID NONE = new UUID(0,0);
    private static final ExecutorService IMPORTS = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("StageLink import").factory());
    private static volatile StageClient current;
    private final AssetTransfers cloud=new AssetTransfers(m->send(m.kind(),m.session(),m.body()),this::note,this::downloaded);
    public static AssetTransfers storage() { return current==null ? null : current.cloud; }
    private final StageNetwork network=new StageNetwork(m->send(m.kind(),m.session(),m.body()));
    public static StageNetwork network() { return current==null ? null : current.network; }
    private final ScreeningClient projection = new ScreeningClient(m -> send(m.kind(),m.session(),m.body()));
    public static ScreeningClient screening() { return current == null ? null : current.projection; }
    private final MicClient mic=new MicClient(m->send(m.kind(),m.session(),m.body()));
    public static MicClient microphone() { return current==null ? null : current.mic; }
    private final ShowClient performance=new ShowClient(m -> send(m.kind(),m.session(),m.body()));
    public static ShowClient show() { return current==null ? null : current.performance; }
    private final StageClock clock = new StageClock();
    private final Map<UUID,StagePeer> links = new HashMap<>();
    private final Map<UUID,GameAsset> relays=new LinkedHashMap<>();
    private final Map<UUID,Long> fallback=new HashMap<>();
    private final Map<Asset,Long> requested = new HashMap<>();
    private final AssetChecks checks=new AssetChecks(AssetStore::verified,StageServices.IO,
            task->MinecraftClient.getInstance().execute(task),this::checked);
    private record Offer(Asset key,long issued) {
        Offer(Asset key) { this(key,System.nanoTime()); }
        boolean expired(long now) { return now-issued>15_000_000_000L; }
    }
    private final Map<UUID,Offer> available = new LinkedHashMap<>();
    private boolean connected, asked, prompt;
    private int tick;
    private String status = "拖入本地歌曲，或选择文件";
    private int imports;
    private String lastRoute = "待检测";
    private String lastFailure = "";
    private long lastNotice;

    public static void register() {
        StageCommands.register();
        ClientPlayConnectionEvents.JOIN.register((h,s,c) -> {
            if (current != null) current.shutdown();
            current = new StageClient();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h,c) -> {
            StageClient old = current;
            current = null;
            if (old != null) c.execute(old::shutdown);
        });
        ClientPlayNetworking.registerGlobalReceiver(StageParcel.ID,(data,ctx)->{
            StageClient client=current;
            ctx.client().execute(()->{ if (client!=null && current==client) client.fragment(data); });
        });
        ClientPlayNetworking.registerGlobalReceiver(StageSignal.ID,(packet,ctx) -> {
            StageClient client = current;
            ctx.client().execute(() -> {
                if (client != null && current == client) client.receive(packet);
            });
        });
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            StageClient client = current;
            if (client != null && c.player != null && c.getNetworkHandler() != null &&
                    ClientPlayNetworking.canSend(StageSignal.ID)) client.update(c);
        });
    }

    public static Long clockOffset() {
        StageClient s = current;
        return s == null ? null : s.clock.offset();
    }

    public static boolean enabled() { return current != null && current.connected; }
    public static String status() { return current == null ? "" : current.status; }

    private void note(String text) {
        status = text;
        var player = MinecraftClient.getInstance().player;
        if (player != null) player.sendMessage(Text.literal("StageLink · " + text), true);
    }

    private void send(StageSignal.Kind kind, UUID id, String body) {
        if (current == this && ClientPlayNetworking.canSend(StageSignal.ID))
            ClientPlayNetworking.send(new StageSignal(kind,id,body));
    }

    public static void consent(boolean allow) {
        StageClient s = current;
        if (s == null) return;
        s.asked = true;
        s.connected = allow;
        if (!allow) { s.clear(); s.cloud.choose(0); }
        s.send(allow ? JOIN : LEAVE,NONE,"");
        s.note(allow ? "本次联机已允许直连与分享" : "已关闭直连，仅播放本机缓存");
        if (allow) List.copyOf(s.requested.keySet()).forEach(s::request);
    }

    private void request(Asset key) {
        if (connected && requested.containsKey(key) && !receiving(key)) checks.request(key);
    }

    private boolean receiving(Asset key) {
        return relays.values().stream().anyMatch(r -> !r.sending && r.key.equals(key)) ||
                links.values().stream().anyMatch(link -> key.equals(link.asset) && !link.sending);
    }

    private void checked(AssetChecks.Result result) {
        if (current!=this || !connected) return;
        var key=result.key();
        if (result.state()==AssetChecks.State.VERIFIED) {
            requested.remove(key);
            for (var id:result.queries()) {
                if (links.containsKey(id) || relays.containsKey(id) || links.size()+relays.size()>=4) continue;
                if (available.size()>=128) available.remove(available.keySet().iterator().next());
                available.put(id,new Offer(key));
                send(HAVE,id,key.uri());
            }
            return;
        }
        if (!result.wanted() || !requested.containsKey(key) || receiving(key)) return;
        if (result.state()==AssetChecks.State.UNREADABLE) {
            note("无法读取共听缓存，请检查文件权限");
            return;
        }
        if (cloud.download(key)) { status="正在查询服主曲库"; return; }
        send(WANT,NONE,key.uri());
    }

    private boolean consumeOffer(UUID id,Asset key) {
        var offer=available.remove(id);
        return offer!=null && offer.key().equals(key) && !offer.expired(System.nanoTime());
    }

    private void downloaded(Asset key,boolean ok) {
        if (current!=this || !connected) return;
        if (ok) {
            requested.remove(key);
            lastRoute="服主曲库";
            note("歌曲已从服主曲库下载并校验");
        } else if (requested.containsKey(key) && !AssetStore.present(key)) {
            status="云端不可用，尝试好友共听";
            send(WANT,NONE,key.uri());
        }
    }

    static void invite() {
        if (current != null && !current.connected) {
            current.asked = false;
            current.prompt = true;
            current.manual = true;
        }
    }

    private boolean manual;
    static String diagnostics() {
        StageClient s = current;
        if (s == null) return "尚未进入世界";
        Long offset = clockOffset();
        return (s.connected ? "已授权" : "未授权") + " · " + s.lastRoute
                + " · 活动传输 " + (s.links.size()+s.relays.size()) + " · 时钟偏移 "
                + (offset == null ? "测量中" : offset+" ms") + "\n" + s.status
                + (s.lastFailure.isBlank() ? "" : "\n最近一次失败 · " + s.lastFailure)
                + "\n/stagelink watch 同屏放映    /stagelink unwatch 退出放映"
                + "\n/stagelink join 申请共听   /stagelink leave 关闭共听";
    }

    private void shutdown() {
        projection.clear();
        mic.clear();
        network.close();
        cloud.cancel(false);
        clear();
    }

    private void clear() {
        links.values().forEach(StagePeer::close);
        links.clear();
        relays.values().forEach(GameAsset::close);
        relays.clear();
        fallback.clear();
        requested.clear();
        checks.clear();
        available.clear();
    }

    private void update(MinecraftClient c) {
        cloud.tick();
        relayTick();
        network.tick();
        performance.tick(c.world);
        projection.tick(c);
        mic.tick(c);
        tick++;
        int phase = tick % 1200;
        if (phase == 1) send(LINK_INFO,NONE,"");
        if (phase == 0) clock.resample();
        if (phase < 50 && phase % 10 == 1) send(PING,clock.ping(System.currentTimeMillis()),"");
        if ((manual || prompt) && !asked && c.currentScreen == null && c.getOverlay() == null &&
                (manual || !c.isInSingleplayer() || c.getNetworkHandler().getPlayerList().size() > 1)) {
            asked = true;
            c.setScreen(new ConfirmScreen(allow -> {
                if (current == this) {
                    consent(allow);
                    c.setScreen(null);
                }
            },Text.literal("加入本次 StageLink 共听？"),
                    Text.literal("允许与同服听众直连，双方可能看到对方的 IP。自动接收当前和下一首，并分享对应的缓存。可用 /stagelink leave 关闭。")));
        }
        if (tick % 100 == 0) {
            long now=System.nanoTime();
            requested.values().removeIf(start -> now-start > 30_000_000_000L);
            available.values().removeIf(offer->offer.expired(now));
        }
        var it = links.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            StagePeer peer = entry.getValue();
            long elapsed = System.nanoTime()-peer.started;
            boolean timeout = elapsed > (peer.bytes == 0 ? 32L : 175L)*1_000_000_000L;
            if (!peer.route.isEmpty()) lastRoute = peer.route;
            if (peer.finished && !peer.sending) {
                if (requested.remove(peer.asset) != null) note("歌曲已校验并缓存");
                // The browser still has to send "ok". Normally the sender closes on that receipt.
                // Bound the grace period when a peer disappears immediately after the last chunk.
                if (System.nanoTime()-peer.finishedAt<2_000_000_000L) continue;
                send(CLOSE,entry.getKey(),"");
                peer.close();
                it.remove();
                continue;
            }
            if (fallback.containsKey(entry.getKey())) continue;
            if (network.canCarry(false) && !peer.finished && (peer.error!=null || peer.bytes==0 && elapsed>10_000_000_000L)) {
                requestBand(entry.getKey());
                continue;
            }
            if (peer.error != null || timeout || peer.finished) {
                if (!peer.finished) {
                    lastFailure = peer.error != null ? peer.error : "连接超时 · " + peer.phase;
                    note(lastFailure);
                } else if (peer.sending) status = "分享完成 · " + lastRoute;
                send(CLOSE,entry.getKey(),"");
                peer.close();
                it.remove();
            } else if (tick % 10 == 0 && peer.size > 0) {
                status = (peer.sending ? "分享 " : "接收 ") + peer.bytes*100/peer.size + "% · " + lastRoute;
            }
        }
    }

    private void requestBand(UUID id) {
        if (fallback.putIfAbsent(id,System.nanoTime())==null) send(BACKUP,id,"");
    }

    private void stopBand(UUID id,boolean tell) {
        fallback.remove(id);
        var job=relays.remove(id);
        if (job!=null) job.close();
        if (tell) send(CLOSE,id,"");
    }

    private void beginBand(StageSignal msg) {
        UUID id=msg.session();
        if (!connected || !network.canCarry(false)) { send(CLOSE,id,""); return; }
        try {
            if (msg.kind()==BAND_SEND) {
                var job=relays.get(id);
                if (job==null || !job.sending || !job.announced || job.size!=Integer.parseInt(msg.body())) {
                    stopBand(id,true);
                    return;
                }
                job.approved=true;
                return;
            }
            if (relays.containsKey(id)) return;
            boolean tx=msg.kind()==BAND_SIZE;
            String[] fields=msg.body().split("[|]",-1);
            Asset key=new Asset(fields[0]);
            var peer=links.get(id);
            if (peer!=null && (peer.sending!=tx || !key.equals(peer.asset))) return;
            if (tx ? peer==null && !consumeOffer(id,key) : !requested.containsKey(key) || AssetStore.present(key)) {
                send(CLOSE,id,"");
                return;
            }
            if (peer!=null) { links.remove(id); peer.close(); }
            if (relays.size()+links.size()>=4 || fields.length!=(tx?1:2)) { send(CLOSE,id,""); return; }
            fallback.remove(id);
            int size=tx ? AssetStore.checkedSize(key) : Integer.parseInt(fields[1]);
            var job=new GameAsset(key,id,tx,size,network.songMax());
            relays.put(id,job);
            note((tx?"中转分享":"中转接收")+" · "+((size+1023)/1024)+" KiB · 预计 "+job.secondsLeft(System.nanoTime())+" 秒 · 占用游戏流量");
        } catch (IllegalArgumentException invalid) {
            stopBand(id,true);
            note("单曲过大或中转授权无效");
        }
    }

    private void fragment(StageParcel packet) {
        if (!network.canCarry(packet.voice())) return;
        if (packet.voice()) { mic.fragment(packet); return; }
        var job=relays.get(packet.session());
        if (job==null || !connected) return;
        try { job.receive(packet); }
        catch (IllegalStateException invalid) { stopBand(packet.session(),true); }
    }

    static void forward(StageParcel fragment) {
        if (ClientPlayNetworking.canSend(StageParcel.ID)) ClientPlayNetworking.send(fragment);
    }

    private void relayTick() {
        if (relays.isEmpty() && fallback.isEmpty()) return;
        for (var id:List.copyOf(fallback.keySet())) {
            if (System.nanoTime()-fallback.get(id)>10_000_000_000L || !network.canCarry(false)) {
                var previous=links.remove(id);
                if (previous!=null) previous.close();
                stopBand(id,true);
            }
        }
        UUID turn=null;
        GameAsset progress=null;
        int sent=0;
        for (var job:List.copyOf(relays.values())) {
            if (!network.canCarry(false) || job.failed()) {
                stopBand(job.id,true);
            } else if (job.done()) {
                if (job.valid()) {
                    requested.remove(job.key);
                    lastRoute="游戏中转";
                    note("已中转并校验歌曲");
                } else note("歌曲校验失败，已丢弃");
                stopBand(job.id,true);
            } else if (job.sending && !job.announced && job.ready()) {
                job.announced=true;
                send(BAND_SIZE,job.id,Integer.toString(job.size));
            } else if (sent<2 && job.sending) {
                StageParcel fragment=job.next();
                if (fragment!=null) { forward(fragment); sent++; if (turn==null) turn=job.id; }
            }
            if (tick%10==0 && !job.done() && relays.containsKey(job.id)
                    && (progress==null || progress.sending && !job.sending
                    || progress.sending==job.sending && job.started<progress.started))
                progress=job;
        }
        if (progress!=null) {
            status=progress.progress(System.nanoTime());
            if (!progress.sending && !mic.live() && tick%60==0 && progress.percent()<100)
                note(status);
        }
        if (turn!=null) relays.put(turn,relays.remove(turn));
    }

    private void receive(StageSignal msg) {
        if (msg.kind()==BAND_SIZE || msg.kind()==BAND_SEND || msg.kind()==BAND_RECEIVE) { beginBand(msg); return; }
        if (msg.kind()==ROUTE_NOTICE) { if (msg.body().length()<=48) note(msg.body()); return; }
        if (msg.kind().storage() || msg.kind()==LINK_INFO) {
            cloud.receive(msg);
            if (msg.kind()!=LINK_INFO) return;
        }
        if (msg.kind()==LINK_INFO || msg.kind()==LINK_ICE || msg.kind()==LINK_TEST) {
            network.receive(msg);
            if (msg.kind()!=LINK_INFO) return;
        }
        if (msg.kind()==SHOW_STATE || msg.kind()==SHOW_CLOCK || msg.kind()==SHOW_ERROR) { performance.receive(msg); return; }
        if (msg.kind().screening() || msg.kind()==SHOW_FILM || msg.kind()==LINK_INFO) { projection.receive(msg); return; }
        if(msg.kind().voice()) { mic.receive(msg);return; }
        UUID id = msg.session();
        if (msg.kind() == PONG) {
            try { clock.pong(id,Long.parseLong(msg.body()),System.currentTimeMillis()); }
            catch (NumberFormatException ignored) {}
            return;
        }
        if (msg.kind() == CLOSE) {
            checks.close(id);
            available.remove(id);
            var relay=relays.get(id);
            if (relay!=null && relay.sending && relay.percent()==100) {
                lastRoute="游戏中转";
                status="分享完成 · "+lastRoute;
            }
            stopBand(id,false);
            StagePeer link = links.remove(id);
            if (link != null) {
                link.close();
                if (!link.route.isEmpty()) lastRoute = link.route;
                if (link.sending && link.finished) status = "分享完成 · " + lastRoute;
                if (!link.sending && AssetStore.known(link.asset)) {
                    if (requested.remove(link.asset) != null) note("歌曲已校验并缓存");
                }
            } else if (Asset.valid(msg.body()) && requested.containsKey(new Asset(msg.body()))) {
                status = "暂无可用分享者，等待持有者上线";
                if (System.nanoTime()-lastNotice > 60_000_000_000L || lastNotice == 0) {
                    note(status);
                    lastNotice = System.nanoTime();
                }
            }
            return;
        }
        if (msg.kind() == OFFER || msg.kind() == ANSWER) {
            StagePeer link = links.get(id);
            if (link != null && link.sending == (msg.kind() == ANSWER)) link.remote(msg.body());
            return;
        }
        if (!Asset.valid(msg.body())) return;
        Asset key = new Asset(msg.body());
        if (msg.kind() == CURRENT || msg.kind() == NEXT) {
            if (!asked && msg.kind() == CURRENT) prompt = true;
            if (requested.containsKey(key) || requested.size()<32) {
                requested.put(key,System.nanoTime());
                if (connected) request(key);
            }
            return;
        }
        if (!connected || links.containsKey(id)) return;
        if (links.size()+relays.size() >= 4) {
            if (msg.kind() == SEND || msg.kind() == RECEIVE) send(CLOSE,id,"");
            return;
        }
        if (msg.kind() == QUERY) {
            checks.query(key,id);
            return;
        }
        if (network.requiresGame(false)) { send(CLOSE,id,""); return; }
        boolean sending = msg.kind() == SEND;
        if (sending ? !consumeOffer(id,key) :
                msg.kind() != RECEIVE || !requested.containsKey(key) || AssetStore.present(key)) return;
        try {
            StagePeer peer = new StagePeer(key,sending,sdp -> MinecraftClient.getInstance().execute(() -> {
                if (links.containsKey(id)) send(sending ? OFFER : ANSWER,id,sdp);
            }));
            links.put(id,peer);
            note(sending ? "正在分享歌曲" : "正在建立共听连接");
        } catch (IOException | LinkageError failed) {
            if (network.canCarry(false)) {
                if (sending) available.put(id,new Offer(key));
                requestBand(id);
                return;
            }
            send(CLOSE,id,"");
            note("浏览器组件尚未就绪，稍后重试");
        }
    }

    /** Called only by the asynchronous decoder. The original timeline catches up after the download. */
    public static File await(String uri, BooleanSupplier cancelled) throws Exception {
        Asset key = new Asset(uri);
        StageClient session = current;
        while (session != null && current == session && !cancelled.getAsBoolean()) {
            if (AssetStore.present(key)) {
                try { return AssetStore.verified(key).toFile(); }
                catch (IOException invalid) { if (AssetStore.present(key)) throw invalid; }
            }
            Thread.sleep(100);
        }
        throw new InterruptedIOException("StageLink 会话已结束");
    }

    public static void choose(BlockPos pos) {
        String file = TinyFileDialogs.tinyfd_openFileDialog("StageLink · 选择本地音乐", "", null,
                "MP3 / WAV / FLAC / OGG / AAC / M4A",false);
        if (file != null) importFiles(pos,List.of(Path.of(file)));
    }

    public static void importFiles(BlockPos pos,List<Path> files) {
        StageClient s = current;
        if (s == null || pos == null) return;
        if (files.size()+s.imports > 32) {
            s.note("每批最多导入 32 首");
            return;
        }
        int ticket=s.cloud.ticket();
        s.note("正在校验本地音频");
        for (Path file : files) {
            s.imports++;
            IMPORTS.execute(() -> {
                if (s != current) return;
                try {
                    var result = AssetStore.importFile(file);
                    MinecraftClient.getInstance().execute(() -> {
                        if (s != current) return;
                        s.imports--;
                        var song = new NeteaseMusicAPI.SongInfo();
                        song.id = result.key().id();
                        song.name = result.title();
                        song.artist = "本地共听";
                        song.album = "";
                        song.albumPic = "";
                        song.playUrl = result.key().uri();
                        song.duration = result.duration();
                        AddSongPacket.send(pos,song);
                        s.note(result.size() > 15_728_640 && ticket<0 ?
                                "大文件将由好友直传，可在联机设置查看云端选项" : "已提交「" + song.name + "」至世界曲库");
                        s.cloud.imported(result,ticket);
                    });
                } catch (Exception | LinkageError failure) {
                    MinecraftClient.getInstance().execute(() -> {
                        if (current == s) {
                            s.imports--;
                            s.note("导入失败，请检查音频内容、解码支持及缓存空间");
                        }
                    });
                }
            });
        }
    }
}
