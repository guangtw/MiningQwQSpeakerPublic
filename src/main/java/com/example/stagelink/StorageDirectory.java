package com.example.stagelink;

import net.minecraft.server.network.ServerPlayerEntity;

import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static com.example.stagelink.StageSignal.Kind.*;

/** One server-side member. Offers expire even if a client vanishes midway through an upload. */
final class StorageDirectory {
    private final Map<Asset,Long> imports = new LinkedHashMap<>();
    private final Map<UUID,Upload> uploads = new HashMap<>();
    private long window, reserved;
    private record Upload(Asset asset,long size,long expiry,boolean granted) {}
    private static final long HOUR = 3_600_000_000_000L;

    static boolean operator(ServerPlayerEntity p) {
        var server=p.getServerWorld().getServer();
        return server.isHost(p.getGameProfile()) || server.getPlayerManager().isOperator(p.getGameProfile());
    }

    static String info(ServerPlayerEntity p) {
        var services=StageServices.get();
        var store=services==null?null:services.storage;
        if (store==null) return "|||0";
        return store.root+"|"+store.publicBase+"|"+store.maxObject+"|"+(operator(p)?"1":"0");
    }

    void added(Asset asset) {
        if (imports.size()>=64) imports.remove(imports.keySet().iterator().next());
        imports.put(asset,System.nanoTime()+120_000_000_000L);
    }

    void clear() { imports.clear(); uploads.clear(); }

    void receive(ServerPlayerEntity player, StageSignal msg, boolean allowed, Consumer<StageSignal> out) {
        var services=StageServices.get();
        if (services==null || services.storage==null) return;
        var store=services.storage;
        var id=msg.session();
        if (msg.kind()==STORE_GET) {
            if (allowed && Asset.valid(msg.body()))
                out.accept(new StageSignal(STORE_GET,id,store.get(new Asset(msg.body())).toASCIIString()));
            return;
        }
        if (!operator(player)) return;
        long now=System.nanoTime();
        uploads.values().removeIf(u->now>=u.expiry);
        if (msg.kind()==STORE_DONE) {
            Upload sent=uploads.get(id);
            if (sent==null || !sent.granted) return;
            var verifying=new Upload(sent.asset,sent.size,sent.expiry,false);
            uploads.put(id,verifying);
            store.check(sent.asset,sent.size,status->{
                if (uploads.remove(id,verifying)) status(out,id,status==200?"ok":"unverified");
            });
            return;
        }
        if (msg.kind()!=STORE_CHECK || uploads.containsKey(id) || uploads.size()>=4) return;
        var f=msg.body().split("[|]",-1);
        if (f.length!=2 || !Asset.valid(f[0]) || !f[1].matches("[1-9][0-9]{1,8}")) return;
        Asset asset=new Asset(f[0]);
        Long until=imports.remove(asset);
        if (until==null || now>until) { status(out,id,"expired"); return; }
        long size=Long.parseLong(f[1]);
        if (size<16 || size>store.maxObject) { status(out,id,"size"); return; }
        if (window==0 || now-window>=HOUR) { reserved=0; window=now; }
        if (reserved+size>1L<<30) { status(out,id,"quota"); return; }
        var attempt=new Upload(asset,size,now+320_000_000_000L,false);
        uploads.put(id,attempt);
        store.check(asset,size,code->{
            if (!uploads.remove(id,attempt)) return;
            if (code==200) { status(out,id,"exists"); return; }
            if (code!=404 || !operator(player)) { status(out,id,code==403?"denied":"unavailable"); return; }
            if (reserved+size>1L<<30) { status(out,id,"quota"); return; }
            reserved+=size;
            var signature=store.sign("PUT",asset,size,Instant.now());
            uploads.put(id,new Upload(asset,size,attempt.expiry,true));
            out.accept(new StageSignal(STORE_PUT,id,signature.toASCIIString()));
        });
    }

    private static void status(Consumer<StageSignal> out,UUID id,String code) {
        out.accept(new StageSignal(STORE_STATUS,id,code));
    }
}
