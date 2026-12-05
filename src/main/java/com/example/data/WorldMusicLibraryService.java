package com.example.data;

import net.minecraft.server.world.ServerWorld;

import java.util.Collection;
import java.nio.file.Path;

/** Entry point for server-side world library access and one-time legacy import. */
public final class WorldMusicLibraryService {
    private WorldMusicLibraryService() {
    }

    public static WorldMusicLibraryState get(ServerWorld world) {
        WorldMusicLibraryState state = WorldMusicLibraryState.get(world);
        if (!state.isLegacyConfigImported()) {
            importLegacyFile(state, LegacySongLibraryImporter.defaultPath());
        }
        return state;
    }

    static boolean importLegacyFile(WorldMusicLibraryState state, Path file) {
        if (state.isLegacyConfigImported()) return false;
        return LegacySongLibraryImporter.tryRead(file)
                .map(songs -> importLegacyConfigOnce(state, songs)).orElse(false);
    }

    static boolean importLegacyConfigOnce(WorldMusicLibraryState state, Collection<WorldSong> legacySongs) {
        if (state == null || state.isLegacyConfigImported()) {
            return false;
        }
        if (legacySongs != null) {
            for (WorldSong song : legacySongs) {
                if (song == null || !song.isValid()) {
                    continue;
                }
                state.upsertCatalogSong(song);
                state.addToLibrary(song.id());
            }
        }
        state.markLegacyConfigImported();
        return true;
    }
}
