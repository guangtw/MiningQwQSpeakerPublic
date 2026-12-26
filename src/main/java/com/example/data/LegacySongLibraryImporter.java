package com.example.data;

import com.example.util.MediaDiagnostics;
import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Read-only bridge for the pre-world-save config/miningqwq/song_library.json file. */
public final class LegacySongLibraryImporter {
    private static final Logger LOGGER = LoggerFactory.getLogger(LegacySongLibraryImporter.class);
    private static final Gson GSON = new Gson();

    private LegacySongLibraryImporter() {
    }

    public static Path defaultPath() {
        return FabricLoader.getInstance().getConfigDir()
                .resolve("miningqwq")
                .resolve("song_library.json");
    }

    public static List<WorldSong> readDefault() {
        return read(defaultPath());
    }

    public static List<WorldSong> read(Path path) {
        return tryRead(path).orElse(List.of());
    }

    static Optional<List<WorldSong>> tryRead(Path path) {
        if (path == null || Files.notExists(path)) {
            return Optional.of(List.of());
        }
        try {
            LegacyFile file = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), LegacyFile.class);
            if (file == null || file.songs == null) {
                throw new IOException("Missing songs array");
            }
            ArrayList<WorldSong> songs = new ArrayList<>();
            for (LegacySong entry : file.songs) {
                if (entry == null) {
                    continue;
                }
                WorldSong song = new WorldSong(entry.id, entry.name, entry.artist, entry.album,
                        entry.playUrl, entry.duration, entry.albumPic);
                if (song.isValid()) {
                    songs.add(song);
                }
            }
            return Optional.of(List.copyOf(songs));
        } catch (IOException | JsonSyntaxException error) {
            LOGGER.error("[LegacySongLibraryImporter] 无法读取旧曲库: " + MediaDiagnostics.failure(error));
            return Optional.empty();
        }
    }

    private static final class LegacyFile {
        List<LegacySong> songs;
    }

    private static final class LegacySong {
        String id;
        String name;
        String artist;
        String album;
        String playUrl;
        long duration;
        String albumPic;
    }
}
