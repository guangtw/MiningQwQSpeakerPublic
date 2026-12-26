package com.example.stagelink;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import static com.example.stagelink.StageSignal.Kind.*;

/** Preferences belong to one connection. A server advertises choices; only the local player selects one. */
public final class StageNetwork {
    private final Consumer<StageSignal> send;
    private List<String> offered=List.of();
    private volatile List<Map<String,String>> credentials=List.of();
    private volatile int mode;
    private int route,songMax,songBudget,voiceBudget;
    public int route() { return route; }
    public int songBudget() { return songBudget; }
    public int voiceBudget() { return voiceBudget; }
    public int songMax() { return songMax; }
    public boolean canCarry(boolean voice) { return route!=0 && (voice?voiceBudget:songBudget)>0; }
    public boolean requiresGame(boolean voice) { return route==2 && canCarry(voice); }

    public void setRoute(int choice) {
        if (choice<0 || choice>2 || choice==route || choice>0 && songBudget+voiceBudget==0) return;
        route=choice;
        send.accept(new StageSignal(LINK_ROUTE,UUID.randomUUID(),Integer.toString(choice)));
    }

    private static int limit(String[] info,int slot,int upper) {
        if (info.length<=slot || !info[slot].matches("[0-9]{1,4}")) return 0;
        return Math.clamp(Integer.parseInt(info[slot]),0,upper);
    }
    private long renewal, expires, nextRequest;
    private UUID pending;
    private ScreeningBridge probe;
    private boolean queued;
    private String report="选择连接方式后，可在这里检测。";
    private boolean success,operator;
    private UUID storageTest;
    private long testStart;
    private String outcome="";
    public boolean operator() { return operator; }
    public boolean testingStorage() { return storageTest!=null; }
    public String storageResult() { return outcome; }

    public void testStorage() {
        if (!operator || storageTest!=null) return;
        storageTest=UUID.randomUUID();
        testStart=System.nanoTime();
        outcome="正在写入并读回 16 字节…";
        send.accept(new StageSignal(LINK_TEST,storageTest,"storage"));
    }

    private void storageTest(StageSignal packet) {
        if (!packet.session().equals(storageTest)) return;
        storageTest=null;
        outcome=switch(packet.body()) {
            case "ok" -> "通过 · 已上传、私有读回并删除";
            case "public" -> "通过 · 已上传、公开读回并删除";
            case "denied" -> "被拒绝 · 请检查密钥、区域和写入权限";
            case "bucket" -> "找不到桶，请检查地址和桶名";
            case "protocol" -> "请检查区域、条件写入或校验头支持";
            case "write" -> "写入失败 · 请检查地址和代理";
            case "read" -> "下载失败 · 请检查读取权限";
            case "cdn" -> "公开地址未能读回，请检查域名和缓存";
            case "mismatch" -> "读回内容有误，已拒绝";
            case "cleanup" -> "未能删除探针 · 请检查 assets/check- 文件";
            case "off" -> "请先配置服务端曲库";
            case "busy", "wait" -> "服务忙，请等 20 秒再试";
            default -> "配置已变化，请重新检测";
        };
    }


    StageNetwork(Consumer<StageSignal> send) { this.send=send; }

    public int mode() { return mode; }
    public boolean offersRelay() { return !offered.isEmpty(); }
    public boolean hasRelay() { return mode>=2 && !credentials.isEmpty(); }
    public boolean checking() { return probe!=null || queued; }
    public String result() { return report; }
    public boolean success() { return success; }
    public String provider() {
        if (offered.isEmpty()) return "服主未开通中继";
        var names=new LinkedHashSet<String>();
        for (var entry:offered) {
            var address=java.net.URI.create("ice://"+entry.substring(entry.indexOf(':')+1));
            names.add(address.getHost());
        }
        return String.join(" · ",names);
    }

    static List<Map<String,String>> ice() {
        var n=StageClient.network();
        if (n==null || n.mode==0) return List.of();
        if (n.mode==1) return List.of(Map.of("urls",IceServerProvider.PUBLIC_STUN));
        return n.credentials;
    }
    static String policy() {
        var n=StageClient.network();
        return n!=null && n.mode==3 ? "relay" : "all";
    }
    static boolean localIceOnly() {
        var n=StageClient.network();
        return n==null || n.mode==0;
    }

    public void choose(int choice) {
        if (choice<0 || choice>3 || choice>=2 && !offersRelay()) return;
        endProbe();
        queued=success=false;
        mode=choice;
        report=switch(choice) {
            case 1 -> "使用 Cloudflare 公共地址检测服务";
            case 2 -> "优先直连，需要时使用服主中继";
            case 3 -> "新连接仅走中继，失败时不会切回直连";
            default -> "仅本地设置，未额外连接公网服务";
        };
        if (choice>=2 && credentials.isEmpty()) request();
    }

    private void request() {
        long now=System.nanoTime();
        if (pending!=null || nextRequest>now || !offersRelay()) return;
        pending=UUID.randomUUID();
        nextRequest=now+16_000_000_000L;
        send.accept(new StageSignal(LINK_ICE,pending,""));
    }

    void receive(StageSignal packet) {
        if (packet.kind()==LINK_TEST) { storageTest(packet); return; }
        if (packet.kind()==LINK_INFO) {
            String[] info=packet.body().split("[|]",-1);
            operator=info.length>9 && info[9].equals("1");
            if (!operator) { storageTest=null; outcome=""; }
            int max=limit(info,6,8),file=limit(info,7,4096),speech=limit(info,8,4096);
            if (max!=songMax || file!=songBudget || speech!=voiceBudget) {
                setRoute(0);
                songMax=max; songBudget=file; voiceBudget=speech;
            }
            var urls=IceServerProvider.addresses(info.length>1 ? info[1] : "");
            if (!urls.equals(offered)) {
                if (mode>=2) choose(0);
                offered=urls;
                pending=null;
                credentials=List.of();
                nextRequest=0;
            }
        } else if (packet.session().equals(pending)) {
            pending=null;
            var fresh=IceServerProvider.decode(packet.body(),offered);
            if (fresh.isEmpty()) {
                report="服主中继未就绪，请稍后重试";
                renewal=System.nanoTime()+60_000_000_000L;
                queued=success=false;
                return;
            }
            credentials=fresh;
            renewal=System.nanoTime()+3_000_000_000_000L;
            expires=System.nanoTime()+3_570_000_000_000L;
            if (queued) test();
        }
    }

    public void test() {
        endProbe();
        success=false;
        if (mode>=2 && credentials.isEmpty()) {
            request();
            queued=pending!=null;
            report=queued ? "正在申请临时中继…" : "中继暂不可用，请稍后重试";
            return;
        }
        queued=false;
        try {
            probe=ScreeningBridge.testNetwork();
            probe.browser.setWindowVisibility(true);
            report="正在启动检测组件…";
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            endProbe();
            report="本机浏览器组件未就绪";
        }
    }

    void tick() {
        long now=System.nanoTime();
        if (storageTest!=null && now-testStart>25_000_000_000L) {
            storageTest=null;
            outcome="检测超时，请检查服务端网络";
        }
        if (pending!=null && now>nextRequest-8_000_000_000L) {
            pending=null;
            report="中继凭据申请超时";
            success=queued=false;
        }
        if (mode>=2 && now>renewal) request();
        if (now>expires && !credentials.isEmpty()) credentials=List.of();
        if (probe==null) return;
        if (probe.lastRequest!=0) report="正在检测可用线路…";
        var event=probe.next();
        if (event!=null && "probe".equals(event.type())) {
            var flags=Set.copyOf(Arrays.asList(event.body().split(",")));
            String relay=flags.contains("tls")?"加密中继可用":flags.contains("tcp")?"TCP 中继可用":
                    flags.contains("relay")?"中继可用":"";
            boolean mapped=flags.contains("mapped");
            boolean host=flags.contains("host");
            String local=flags.contains("ipv6")?"发现 IPv6 地址":host?"发现本地地址":"未发现本地地址";
            if (!relay.isEmpty()) report=relay+(mapped?" · 公网地址已获取":"");
            else if (mode>=2) report="未取得中继地址 · "+local;
            else if (mapped) report="公网地址已获取 · "+local;
            else report=local+(mode==1?" · 公网检测无响应":" · 需要双方实连确认");
            success=mode>=2 ? !relay.isEmpty() : mapped;
            endProbe();
        } else if (probe.lastRequest==0 ? now-probe.started>12_000_000_000L : now-probe.lastRequest>5_000_000_000L) {
            report=probe.lastRequest==0 ? "检测组件未能启动，请稍后重试" : "检测超时，请检查本机网络组件";
            endProbe();
        }
    }

    private void endProbe() {
        if (probe!=null) probe.close();
        probe=null;
    }

    void close() {
        endProbe();
        credentials=List.of();
        offered=List.of();
        pending=null;
        mode=0;
    }
}
