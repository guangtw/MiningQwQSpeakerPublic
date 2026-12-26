package com.example.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable named playlist stored at world scope. */
public record WorldPlaylist(
        String playlistId,
        String name,
        String source,
        List<String> trackSongIds,
        String coverUrl) {

    public WorldPlaylist {
        playlistId = CatalogFields.id(playlistId);
        name = CatalogFields.text(name, 256);
        source = CatalogFields.text(source, 64);
        coverUrl = CatalogFields.url(coverUrl, 2048);
        ArrayList<String> tracks = new ArrayList<>();
        if (trackSongIds != null) {
            for (String id : trackSongIds) {
                if (tracks.size() >= CatalogFields.SONGS) break;
                String cleanId = CatalogFields.id(id);
                if (!cleanId.isBlank()) {
                    tracks.add(cleanId);
                }
            }
        }
        trackSongIds = Collections.unmodifiableList(tracks);
    }

    public boolean isValid() {
        return !playlistId.isBlank();
    }
}
