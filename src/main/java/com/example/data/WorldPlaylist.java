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
        playlistId = clean(playlistId);
        name = clean(name);
        source = clean(source);
        coverUrl = clean(coverUrl);
        ArrayList<String> tracks = new ArrayList<>();
        if (trackSongIds != null) {
            for (String id : trackSongIds) {
                String cleanId = clean(id);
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

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
