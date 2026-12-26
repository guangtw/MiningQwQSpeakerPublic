package com.example.stagelink;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Content-addressed client cache. Hashing and publication run on I/O workers.
 * Only a confirmed format or digest mismatch may remove an existing regular file. */
final class AssetCache {
    private record Stamp(Object identity, long bytes, FileTime modified) {}
    record Prepared(Path part, Asset key, Stamp stamp) {}
    private final Path root;
    private final long quota;
    // Quota limits bytes on disk, not the number of tiny files or deleted paths.
    // Do not lock this index for the duration of an inspection or a move.
    private final Map<Asset,Stamp> checked = Collections.synchronizedMap(new LinkedHashMap<>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Asset,Stamp> eldest) {
            return size()>4096;
        }
    });

    AssetCache(Path root, long quota) {
        this.root=root;
        this.quota=quota;
    }

    Path temp() throws IOException {
        Files.createDirectories(root);
        return Files.createTempFile(root,"incoming-",".part");
    }

    Path file(Asset key) { return root.resolve(key.name()); }

    private static Stamp stamp(Path path) throws IOException {
        var data=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!data.isRegularFile()) throw new FileNotFoundException("不是本机缓存文件");
        return new Stamp(data.fileKey(),data.size(),data.lastModifiedTime());
    }

    boolean known(Asset key) {
        var previous=checked.get(key);
        if (previous==null) return false;
        try { return previous.equals(stamp(file(key))); }
        catch (IOException unavailable) { return false; }
    }

    /** A size hint for planning game relay. The sender still rechecks all
     * bytes asynchronously before announcing the size to the server. */
    int checkedSize(Asset key) {
        Stamp stamp=checked.get(key);
        return stamp==null ? 0 : Math.toIntExact(stamp.bytes());
    }

    private static Asset inspect(Path path, String ext) throws IOException {
        try (var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            return Asset.inspect(in,ext);
        }
    }

    Prepared prepare(Path part, String ext) throws IOException {
        if (!root.equals(part.getParent()) || !part.getFileName().toString().endsWith(".part"))
            throw new IOException("仅可提交临时缓存");
        Stamp before=stamp(part);
        Asset key=inspect(part,ext);
        if (!before.equals(stamp(part))) throw new IOException("临时缓存已改变，请重试");
        return new Prepared(part,key,before);
    }

    Path verified(Asset key, boolean sharing) throws IOException {
        Path path=file(key);
        Stamp before=stamp(path);
        // Always verify bytes before offering them to a different computer.
        if (!sharing && before.equals(checked.get(key))) return path;
        boolean matches;
        try {
            matches=before.bytes()<=Asset.LIMIT && key.equals(inspect(path,key.extension()));
        } catch (Asset.InvalidContent badHeader) {
            matches=false;
        }
        synchronized (this) {
            // A different download may have replaced a corrupt file during inspection.
            if (!before.equals(stamp(path))) throw new IOException("缓存已改变，请重试");
            if (!matches) {
                checked.remove(key);
                Files.deleteIfExists(path);
                throw new Asset.InvalidContent("缓存校验失败");
            }
            checked.put(key,before);
            return path;
        }
    }

    void receive(Path part, Asset key, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
        var incoming=prepare(part,key.extension());
        if (!key.equals(incoming.key())) throw new Asset.InvalidContent("歌曲摘要不匹配");
        commit(incoming,cancelled);
    }

    synchronized void commit(Prepared incoming, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
        Path part=incoming.part();
        Asset key=incoming.key();
        if (!root.equals(part.getParent()) || !incoming.stamp().equals(stamp(part)))
            throw new IOException("临时缓存已改变，请重试");
        Path target=file(key);
        if (Files.exists(target,LinkOption.NOFOLLOW_LINKS)) {
            try {
                verified(key,true);
                Files.deleteIfExists(part);
                return;
            } catch (Asset.InvalidContent corrupt) {
                // Only this error guarantees removal. I/O errors and links are left intact.
            }
        }
        long bytes=incoming.stamp().bytes();
        try (DirectoryStream<Path> cache=Files.newDirectoryStream(root)) {
            for (Path p:cache) {
                if (!p.equals(part) && Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)) bytes+=Files.size(p);
                if (bytes>quota) throw new IOException("共听缓存已达 2 GiB，请清理 audio_cache/stagelink");
            }
        }
        // Revocation can happen while hashing a large file or waiting for another commit.
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
        if (!incoming.stamp().equals(stamp(part))) throw new IOException("临时缓存已改变，请重试");
        Files.move(part,target,StandardCopyOption.ATOMIC_MOVE);
        if (!incoming.stamp().equals(stamp(target))) throw new IOException("缓存已改变，请重试");
        checked.put(key,incoming.stamp());
    }
}
