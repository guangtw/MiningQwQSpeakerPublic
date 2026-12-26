package com.example.stagelink;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** One small song. Bounded before allocation, file IO off the render thread. */
final class GameAsset {
    final Asset key;
    final UUID id;
    final boolean sending;
    final int size;
    final long started=System.nanoTime();
    private final CompletableFuture<byte[]> bytes;
    private CompletableFuture<Boolean> verified;
    private int index, offset;
    private volatile boolean closed;
    boolean approved, announced;

    GameAsset(Asset key,UUID id,boolean sending,int size,int cap) {
        if (cap<1 || cap>8 || size<16 || size>(cap<<20)) throw new IllegalArgumentException();
        this.key=key;
        this.id=id;
        this.size=size;
        this.sending=sending;
        bytes=sending ? CompletableFuture.supplyAsync(this::read,StageServices.IO)
                : CompletableFuture.completedFuture(new byte[size]);
    }

    private byte[] read() {
        try (var in=Files.newInputStream(AssetStore.forSharing(key), LinkOption.NOFOLLOW_LINKS)) {
            byte[] data=in.readNBytes(size);
            if (data.length==size && in.read()==-1) return data;
        } catch (IOException ignored) {}
        throw new IllegalStateException("缓存已改变");
    }

    void receive(StageParcel packet) {
        if (closed || sending || packet.voice() || packet.index()!=index ||
                packet.data().length!=Math.min(size-offset,RelayBudget.BLOCK)) throw new IllegalStateException();
        var buffer=bytes.join();
        System.arraycopy(packet.data(),0,buffer,offset,packet.data().length);
        index++;
        offset+=packet.data().length;
        if (offset==size) verified=CompletableFuture.supplyAsync(()->{
            try {
                Path part=AssetStore.temp();
                try {
                    Files.write(part,buffer);
                    if (closed) return false;
                    AssetStore.receive(part,key,()->closed);
                    return true;
                } finally { Files.deleteIfExists(part); }
            } catch (IOException failed) { return false; }
        },StageServices.IO);
    }

    StageParcel next() {
        if (!sending || !approved || closed || !bytes.isDone() || offset>=size) return null;
        int end=Math.min(size,offset+RelayBudget.BLOCK);
        byte[] data=Arrays.copyOfRange(bytes.join(),offset,end);
        offset=end;
        return new StageParcel(id,false,index++,data);
    }

    int percent() { return offset*100/size; }
    /** One block per transfer per client tick. Correct for low tick rate once bytes arrive. */
    int secondsLeft(long now) {
        if (offset>=size) return 0;
        double elapsed=(now-started)/1_000_000_000.0;
        double rate=RelayBudget.BLOCK*20.0;
        if (offset>0 && elapsed>=1.5) rate=Math.min(rate,offset/elapsed);
        return (int)Math.clamp(Math.ceil((size-offset)/rate),1,170);
    }

    String progress(long now) {
        if (offset==size) return sending ? "已发送，等待校验" : "正在校验歌曲";
        return "游戏中转 · "+percent()+"% · 约剩 "+secondsLeft(now)+" 秒";
    }
    boolean done() { return verified!=null && verified.isDone(); }
    boolean valid() { return done() && !verified.isCompletedExceptionally() && verified.join(); }
    boolean ready() { return bytes.isDone() && !bytes.isCompletedExceptionally(); }
    boolean failed() { return bytes.isCompletedExceptionally() || System.nanoTime()-started>170_000_000_000L; }
    void close() { closed=true; }
}
