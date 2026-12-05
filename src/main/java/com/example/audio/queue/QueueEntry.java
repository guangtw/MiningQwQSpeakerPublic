package com.example.audio.queue;

/** Stable queue identity allows duplicate songs and revision-safe edits. */
public record QueueEntry(long entryId, String songId) {
    public QueueEntry {
        if (entryId <= 0L) {
            throw new IllegalArgumentException("entryId must be positive");
        }
        songId = songId == null ? "" : songId.trim();
        if (songId.isBlank()) {
            throw new IllegalArgumentException("songId is required");
        }
    }
}
