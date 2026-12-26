package com.example.stagelink;

import com.example.audio.AudioPlayer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.nio.file.*;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Only verified content in our private cache can be served. Never serve a path from a packet. */
public final class AssetStore {
    private static final AssetCache CACHE = new AssetCache(
            FabricLoader.getInstance().getGameDir().resolve("audio_cache/stagelink"), 2L << 30);
    public record Imported(Asset key, String title, long duration, long size) {}

    static Path temp() throws IOException { return CACHE.temp(); }
    static Path file(Asset key) { return CACHE.file(key); }
    static boolean known(Asset key) { return CACHE.known(key); }
    static int checkedSize(Asset key) { return CACHE.checkedSize(key); }
    static boolean present(Asset key) { return Files.isRegularFile(file(key),LinkOption.NOFOLLOW_LINKS); }
    static Path verified(Asset key) throws IOException { return CACHE.verified(key,false); }
    static Path forSharing(Asset key) throws IOException { return CACHE.verified(key,true); }

    static void receive(Path part, Asset expected, BooleanSupplier cancelled) throws IOException {
        CACHE.receive(part,expected,cancelled);
    }

    public static Imported importFile(Path source) throws Exception {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || Files.size(source) > Asset.LIMIT)
            throw new IOException("请选择不超过 128 MiB 的本地音频");
        String name = source.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 1) throw new IOException("缺少音频扩展名");
        String ext = name.substring(dot+1).toLowerCase(Locale.ROOT);
        Path part = temp();
        try {
            try (var in = Files.newInputStream(source,LinkOption.NOFOLLOW_LINKS);
                    var out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[65536];
                long total = 0;
                for (int n; (n = in.read(buffer)) != -1;) {
                    if ((total += n) > Asset.LIMIT) throw new IOException("文件过大");
                    out.write(buffer,0,n);
                }
            }
            var incoming = CACHE.prepare(part,ext);
            Asset key = incoming.key();
            long duration = duration(part,ext);
            CACHE.commit(incoming,Thread.currentThread()::isInterrupted);
            return new Imported(key,name.substring(0,dot),duration,Files.size(file(key)));
        } finally {
            Files.deleteIfExists(part);
        }
    }

    public static javax.sound.sampled.AudioInputStream open(File file, String ext) throws Exception {
        return ext.equals("ogg") ? VorbisInput.open(file) : AudioPlayer.openPlayableAudioStream(file);
    }

    private static long duration(Path file,String ext) throws Exception {
        try (var stream = open(file.toFile(),ext)) {
            var format = stream.getFormat();
            double rate = format.getFrameRate()*format.getFrameSize();
            if (!(rate > 0)) throw new IOException("无效的音频采样率");
            byte[] block = new byte[65536];
            long bytes = 0;
            for (int n; (n = stream.read(block)) > 0;) {
                bytes += n;
                if (bytes > rate*21600 || Thread.currentThread().isInterrupted()) throw new IOException("音频过长或已取消");
            }
            if (bytes < rate/10) throw new IOException("音频过短或解码失败");
            return Math.round(bytes*1000.0/rate);
        }
    }
}
