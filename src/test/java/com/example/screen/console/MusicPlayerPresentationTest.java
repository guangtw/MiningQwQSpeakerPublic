package com.example.screen.console;

import com.example.audio.queue.QueueEntry;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MusicPlayerPresentationTest {
    @Test
    public void synchronizedDurationWinsOverMetadata() {
        assertEquals(446_000, MusicPlayerPresentation.resolveDurationMs(446_000, 215L));
    }

    @Test
    public void metadataDurationIsUsedOnlyAsFallback() {
        assertEquals(215_000, MusicPlayerPresentation.resolveDurationMs(0, 215L));
        assertEquals(215_000, MusicPlayerPresentation.resolveDurationMs(0, 215_000L));
    }

    @Test
    public void legacyQueueKeepsCurrentSongVisibleBeforeSnapshotArrives() {
        var rows = MusicPlayerPresentation.queueRows(List.of(), 0L, List.of("hotel"), 0);
        assertEquals(1, rows.size());
        assertEquals("hotel", rows.get(0).songId());
        assertTrue(rows.get(0).current());
        assertFalse(rows.get(0).editable());
    }

    @Test
    public void revisionedQueueMarksCurrentEntryEditable() {
        var rows = MusicPlayerPresentation.queueRows(
                List.of(new QueueEntry(4L, "a"), new QueueEntry(5L, "b")), 5L, List.of("old"), 0);
        assertEquals(2, rows.size());
        assertFalse(rows.get(0).current());
        assertTrue(rows.get(1).current());
        assertTrue(rows.get(1).editable());
    }
}
