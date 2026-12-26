package com.example.stagelink;

import com.example.audio.AudioPlayer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Only verified content in our private cache can be served. Never serve a path from a packet. */
public final class AssetStore {
    private static final Path ROOT = FabricLoader.getInstance().getGameDir().resolve("audio_cache/stagelink");
    private static final long QUOTA = 2L << 30;
    private static final ConcurrentHashMap<Asset,Stamp> checked = new ConcurrentHashMap<>();
    private record Stamp(long bytes, long time) {}
    public record Imported(Asset key, String title, long duration, long size) {}

    static Path temp() throws IOException {
        Files.createDirectories(ROOT);
        return Files.createTempFile(ROOT,"incoming-",".part");
    }

    static Path file(Asset key) { return ROOT.resolve(key.name()); }

    static boolean present(Asset key) {
        return Files.isRegularFile(file(key), LinkOption.NOFOLLOW_LINKS);
    }

    static Path verified(Asset key) throws IOException {
        Path p = file(key);
        if (!present(key)) throw new FileNotFoundException();
        Stamp stamp = new Stamp(Files.size(p),Files.getLastModifiedTime(p).toMillis());
        if (!stamp.equals(checked.get(key))) {
            if (!key.equals(inspect(p,key.extension()))) {
                checked.remove(key);
                Files.deleteIfExists(p);
                throw new IOException("缓存校验失败");
            }
            checked.put(key,stamp);
        }
        return p;
    }

    private static Asset inspect(Path p, String ext) throws IOException {
        try (InputStream input = Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)) {
            return Asset.inspect(input,ext);
        }
    }

    static void receive(Path part, Asset expected) throws IOException {
        if (!expected.equals(inspect(part,expected.extension()))) throw new IOException("歌曲摘要不匹配");
        commit(part,expected);
    }

    private static synchronized void commit(Path part, Asset key) throws IOException {
        Path target = file(key);
        if (present(key)) {
            try {
                verified(key);
                Files.deleteIfExists(part);
                return;
            } catch (IOException corrupt) {
                if (present(key)) throw corrupt;
            }
        }
        long bytes = Files.size(part);
        try (DirectoryStream<Path> cache = Files.newDirectoryStream(ROOT)) {
            for (Path p : cache) {
                if (!p.equals(part) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) bytes += Files.size(p);
                if (bytes > QUOTA) throw new IOException("共听缓存已达 2 GiB，请清理 audio_cache/stagelink");
            }
        }
        Files.move(part,target,StandardCopyOption.ATOMIC_MOVE);
        checked.put(key,new Stamp(Files.size(target),Files.getLastModifiedTime(target).toMillis()));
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
            Asset key = inspect(part,ext);
            long duration = duration(part,ext);
            commit(part,key);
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