package com.example.screen.console;

import com.example.audio.queue.QueueEntry;

import java.util.ArrayList;
import java.util.List;

/** Pure player state projection shared by rendering and input handling. */
public final class MusicPlayerPresentation {
    private MusicPlayerPresentation() {
    }

    public record QueueRow(long entryId, String songId, boolean current, boolean editable) {
    }

    public static int resolveDurationMs(int synchronizedDurationMs, long metadataDuration) {
        if (synchronizedDurationMs > 0) {
            return synchronizedDurationMs;
        }
        if (metadataDuration <= 0L) {
            return 0;
        }
        long milliseconds = metadataDuration > 10_000L ? metadataDuration : metadataDuration * 1000L;
        return (int) Math.min(Integer.MAX_VALUE, milliseconds);
    }

    public static List<QueueRow> queueRows(
            List<QueueEntry> authoritative,
            long currentEntryId,
            List<String> fallbackSongIds,
            int fallbackCurrentIndex) {
        if (authoritative != null && !authoritative.isEmpty()) {
            ArrayList<QueueRow> rows = new ArrayList<>(authoritative.size());
            for (QueueEntry entry : authoritative) {
                rows.add(new QueueRow(entry.entryId(), entry.songId(),
                        entry.entryId() == currentEntryId, true));
            }
            return List.copyOf(rows);
        }
        if (fallbackSongIds == null || fallbackSongIds.isEmpty()) {
            return List.of();
        }
        ArrayList<String> cleanIds = new ArrayList<>(fallbackSongIds.size());
        for (String songId : fallbackSongIds) {
            if (songId != null && !songId.isBlank()) {
                cleanIds.add(songId.trim());
            }
        }
        if (cleanIds.isEmpty()) {
            return List.of();
        }
        int current = Math.max(0, Math.min(fallbackCurrentIndex, cleanIds.size() - 1));
        ArrayList<QueueRow> rows = new ArrayList<>(cleanIds.size());
        for (int i = 0; i < cleanIds.size(); i++) {
            rows.add(new QueueRow(-(i + 1L), cleanIds.get(i), i == current, false));
        }
        return List.copyOf(rows);
    }
}
