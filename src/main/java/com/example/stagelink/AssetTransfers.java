package com.example.stagelink;

import com.example.util.SafeUrlPolicy;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.*;

import static com.example.stagelink.StageSignal.Kind.*;

/** Local opt-in cloud transport. Only a job for the exact imported or requested object can access the network. */
public final class AssetTransfers {
    private final Consumer<StageSignal> send;
    private final Consumer<String> notify;
    private final BiConsumer<Asset,Boolean> finish;
    private final Map<UUID,Job> jobs=new LinkedHashMap<>();
    private final Map<Asset,Long> unavailable=new HashMap<>();
    private final Queue<Runnable> results=new ConcurrentLinkedQueue<>();
    private String root="", publicBase="";
    private boolean operator;
    private int mode, generation;
    private long max;
    private String message="";
    private int uploaded, downloaded;

    private static final class Job {
        final UUID id=UUID.randomUUID();
        final Asset asset;
        final long size;
        final String base;
        volatile boolean cancelled;
        long deadline;
        boolean started;
        Job(Asset asset,long size,String base) {
            this.asset=asset; this.size=size; this.base=base;
        }
        boolean upload() { return size>0; }
        void check() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        }
    }

    AssetTransfers(Consumer<StageSignal> send, Consumer<String> notify, BiConsumer<Asset,Boolean> finish) {
        this.send=send;
        this.notify=notify;
        this.finish=finish;
    }

    public int mode() { return mode; }
    public boolean enabled() { return !root.isEmpty(); }
    public boolean canUpload() { return operator; }
    public int uploaded() { return uploaded; }
    public int downloaded() { return downloaded; }
    public String status() { return message; }
    public String source() { return publicBase.isEmpty() ? root : publicBase; }
    public String target() { return root; }
    public boolean published() { return !publicBase.isEmpty(); }
    public long maxMiB() { return max>>20; }

    public void choose(int choice) {
        if (choice<0 || choice>2 || choice>0 && !enabled() || choice==2 && !operator || choice==mode) return;
        cancel(true);
        mode=choice;
        message=switch(choice) {
            case 2 -> "将上传之后选中的歌曲，关闭后保留已上传的文件";
            case 1 -> "已允许从服主曲库下载，失败时可回到好友共听";
            default -> "已关闭本次云端传歌";
        };
    }

    void cancel(boolean fallback) {
        generation++;
        for (var job:jobs.values()) {
            job.cancelled=true;
            if (fallback && !job.upload()) finish.accept(job.asset,false);
        }
        jobs.clear();
        unavailable.clear();
    }

    private void configure(String data) {
        String[] f=data.split("[|]",-1);
        String write="",read="";
        boolean privileged=false;
        long bytes=0;
        if (f.length>=6 && !f[2].isBlank()) {
            try {
                String dest=StageServices.endpoint(f[2]).toASCIIString();
                String source=f[3].isEmpty()?"":StageServices.endpoint(f[3]).toASCIIString();
                long limit=Long.parseLong(f[4]);
                if (limit>=16 && limit<=Asset.LIMIT && dest.length()<=500 && source.length()<=500) {
                    write=dest; read=source; bytes=limit; privileged="1".equals(f[5]);
                }
            } catch (IllegalArgumentException ignored) {}
        }
        if (!write.equals(root) || !read.equals(publicBase) || bytes!=max || operator!=privileged) {
            choose(0);
            root=write; publicBase=read; max=bytes; operator=privileged;
            message=enabled() ? "默认不上传、不下载。授权仅本次联机有效。" : "服主未开放云端曲库";
        }
    }

    int ticket() { return mode==2 ? generation : -1; }

    void imported(AssetStore.Imported song,int ticket) {
        if (mode!=2 || generation!=ticket || !operator) return;
        if (song.size()>max || jobs.size()>=36) {
            notify.accept("已本地导入，曲目过大或云端队列已满");
            return;
        }
        var job=new Job(song.key(),song.size(),root);
        jobs.put(job.id,job);
    }

    boolean download(Asset asset) {
        if (mode==0 || unavailable.getOrDefault(asset,0L)>System.nanoTime()) return false;
        if (jobs.values().stream().anyMatch(j->!j.upload() && j.asset.equals(asset))) return true;
        if (jobs.values().stream().filter(j->!j.upload()).count()>=3) return false;
        var job=new Job(asset,0,source());
        jobs.put(job.id,job);
        request(job);
        return true;
    }

    private void request(Job job) {
        job.deadline=System.nanoTime()+9_000_000_000L;
        send.accept(new StageSignal(job.upload()?STORE_CHECK:STORE_GET,job.id,
                job.asset.uri()+(job.upload()?"|"+job.size:"")));
    }

    void tick() {
        for (Runnable r;(r=results.poll())!=null;) r.run();
        if (jobs.isEmpty()) return;
        long now=System.nanoTime();
        int active=(int)jobs.values().stream().filter(j->j.upload() && j.deadline!=0).count();
        for (var job:List.copyOf(jobs.values())) {
            if (job.deadline==0) {
                if (active<2) { active++; request(job); }
            } else if (now>=job.deadline) complete(job,false,"云端连接超时");
        }
    }

    private void complete(Job job,boolean ok,String text) {
        if (!jobs.remove(job.id,job)) return;
        job.cancelled=true;
        message=text;
        if (job.upload()) {
            if (ok) uploaded++;
            notify.accept(text);
        } else {
            if (ok) downloaded++;
            else {
                if (unavailable.size()>=64) unavailable.clear();
                unavailable.put(job.asset,System.nanoTime()+45_000_000_000L);
            }
            finish.accept(job.asset,ok);
        }
    }

    void receive(StageSignal packet) {
        if (packet.kind()==LINK_INFO) { configure(packet.body()); return; }
        var job=jobs.get(packet.session());
        if (job==null || job.cancelled || job.deadline==0) return;
        if (packet.kind()==STORE_STATUS && job.upload()) {
            String status=packet.body();
            complete(job,status.equals("ok") || status.equals("exists"),switch(status) {
                case "ok" -> "云端曲目已核验";
                case "exists" -> "云端已有这首歌，已跳过上传";
                case "denied" -> "存储拒绝访问，请服主检查桶权限";
                case "quota" -> "本小时上传额度已用完";
                case "size" -> "超过服主设置的单曲上限";
                default -> "云端未能确认歌曲，仍可本地共听";
            });
            return;
        }
        if (job.started || packet.kind()!=(job.upload()?STORE_PUT:STORE_GET)) return;
        job.started=true;
        job.deadline=System.nanoTime()+180_000_000_000L;
        String url=packet.body();
        StageServices.IO.execute(()->{
            try {
                job.check();
                transfer(job,url);
                job.check();
                results.add(()->{
                    if (job.cancelled) return;
                    if (job.upload()) {
                        job.deadline=System.nanoTime()+9_000_000_000L;
                        send.accept(new StageSignal(STORE_DONE,job.id,""));
                    } else complete(job,true,"已从服主曲库下载并校验");
                });
            } catch (IOException | RuntimeException unavailable) {
                results.add(()->complete(job,false,job.upload()?"上传未成功，仍可本地共听":"云端未命中，尝试好友共听"));
            }
        });
    }

    static URI bound(String raw,String base,Asset key) throws IOException {
        if (raw.length()>4096) throw new IOException();
        URI uri=URI.create(raw);
        if (uri.getRawFragment()!=null || !raw.split("[?]",2)[0].equals(base+AssetStorageProvider.object(key)))
            throw new IOException();
        return uri;
    }

    private static void checkOrigin(URI uri) throws IOException {
        // A remote server cannot grant itself access to the player's localhost.
        if ("https".equals(uri.getScheme())) { SafeUrlPolicy.resolve(uri.toASCIIString()); return; }
        if (!"127.0.0.1".equals(uri.getHost()) || !"http".equals(uri.getScheme()) || uri.getPort()<=0)
            throw new IOException();
        var props=new Properties();
        var file=FabricLoader.getInstance().getConfigDir().resolve("miningqwq/stagelink.properties");
        try (var in=Files.newBufferedReader(file)) { props.load(in); }
        if (!("http://"+uri.getRawAuthority()).equals(props.getProperty("localStorageOrigin"))) throw new IOException();
    }

    private static void transfer(Job job,String raw) throws IOException {
        URI uri=bound(raw,job.base,job.asset);
        checkOrigin(uri);
        var conn=(HttpURLConnection)uri.toURL().openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(10000);
        try {
            job.check();
            if (job.upload()) {
                Path source=AssetStore.forSharing(job.asset);
                job.check();
                if (Files.size(source)!=job.size || uri.getRawQuery()==null) throw new IOException();
                conn.setRequestMethod("PUT");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(job.size);
                conn.setRequestProperty("Content-Type",AssetStorageProvider.MIME);
                conn.setRequestProperty("If-None-Match","*");
                if (uri.getRawQuery().contains("x-amz-checksum-sha256"))
                    conn.setRequestProperty("x-amz-checksum-sha256",AssetStorageProvider.checksum(job.asset));
                try (var in=Files.newInputStream(source,LinkOption.NOFOLLOW_LINKS);var out=conn.getOutputStream()) {
                    copy(job,in,out,job.size);
                }
                int code=conn.getResponseCode();
                if (code!=200 && code!=201 && code!=204 && code!=412) throw new IOException();
                return;
            }
            if (conn.getResponseCode()!=200) throw new IOException();
            long bytes=conn.getContentLengthLong();
            if (bytes<16 || bytes>Asset.LIMIT) throw new IOException();
            Path part=AssetStore.temp();
            try {
                try (var in=conn.getInputStream();var out=Files.newOutputStream(part)) { copy(job,in,out,bytes); }
                job.check();
                AssetStore.receive(part,job.asset,()->job.cancelled);
            } finally { Files.deleteIfExists(part); }
        } finally { conn.disconnect(); }
    }

    private static void copy(Job job,InputStream in,OutputStream out,long size) throws IOException {
        byte[] block=new byte[65536];
        long total=0;
        for (int n;(n=in.read(block))!=-1;) {
            job.check();
            if ((total+=n)>size) throw new IOException();
            out.write(block,0,n);
        }
        if (total!=size) throw new IOException();
    }
}
