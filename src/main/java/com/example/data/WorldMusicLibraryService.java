package com.example.data;

import net.minecraft.server.world.ServerWorld;

import java.util.Collection;

/** Entry point for server-side world library access and one-time legacy import. */
public final class WorldMusicLibraryService {
    private WorldMusicLibraryService() {
    }

    public static WorldMusicLibraryState get(ServerWorld world) {
        WorldMusicLibraryState state = WorldMusicLibraryState.get(world);
        importLegacyConfigOnce(state, LegacySongLibraryImporter.readDefault());
        return state;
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
