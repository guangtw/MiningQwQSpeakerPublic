package com.example.audio.queue;

import net.minecraft.nbt.NbtCompound;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class ConsolePlaybackQueueTest {

    @Test
    public void contextReplacementAllowsDuplicatesAndSupportsPlayNextAndAppend() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(7L);
        queue.replaceContext(List.of("a", "b", "a"), 1);

        assertEquals("b", queue.current().songId());
        assertEquals(List.of("a", "b", "a"), queue.songIds());

        queue.insertNext("next");
        queue.append("tail");
        assertEquals(List.of("a", "b", "next", "a", "tail"), queue.songIds());
        assertEquals("next", queue.nextManual().songId());
    }

    @Test
    public void staleRevisionCannotReorderOrRemoveQueueEntries() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(1L);
        queue.replaceContext(List.of("a", "b", "c"), 0);
        long revision = queue.revision();
        long cId = queue.entries().get(2).entryId();

        queue.append("d");

        assertFalse(queue.moveEntry(cId, 1, revision));
        assertFalse(queue.removeEntry(cId, revision));
        assertTrue(queue.moveEntry(cId, 1, queue.revision()));
        assertEquals(List.of("a", "c", "b", "d"), queue.songIds());
    }

    @Test
    public void movingAnUpcomingEntryDownUsesItsFinalTargetIndex() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(2L);
        queue.replaceContext(List.of("a", "b", "c", "d"), 0);
        long bId = queue.entries().get(1).entryId();

        assertTrue(queue.moveEntry(bId, 2, queue.revision()));
        assertEquals(List.of("a", "c", "b", "d"), queue.songIds());
    }

    @Test
    public void playbackModesHaveDistinctEndAndCompletionBehavior() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(3L);
        queue.replaceContext(List.of("a", "b"), 1);

        queue.setMode(PlaybackMode.SEQUENTIAL);
        assertNull(queue.onTrackCompleted());

        queue.setMode(PlaybackMode.REPEAT_ALL);
        assertEquals("a", queue.onTrackCompleted().songId());

        queue.setMode(PlaybackMode.REPEAT_ONE);
        assertEquals("a", queue.onTrackCompleted().songId());
        assertEquals("b", queue.nextManual().songId());
        assertNull(queue.nextManual());
    }

    @Test
    public void shuffleDoesNotRepeatWithinCycleAndPreviousUsesRealHistory() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(1234L);
        queue.replaceContext(List.of("a", "b", "c", "d"), 0);
        queue.setMode(PlaybackMode.SHUFFLE);

        String first = queue.current().songId();
        String second = queue.nextManual().songId();
        String third = queue.nextManual().songId();
        String fourth = queue.nextManual().songId();

        assertEquals(4, java.util.Set.of(first, second, third, fourth).size());
        assertEquals(third, queue.previousManual().songId());
        assertEquals(fourth, queue.nextManual().songId());
        String nextCycle = queue.nextManual().songId();
        assertNotEquals(fourth, nextCycle);
    }

    @Test
    public void nbtRoundTripKeepsStableEntriesModeAndCurrentItem() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(99L);
        queue.replaceContext(List.of("a", "a", "b"), 1);
        queue.setMode(PlaybackMode.REPEAT_ALL);
        queue.insertNext("x");

        NbtCompound encoded = queue.writeNbt(new NbtCompound());
        ConsolePlaybackQueue decoded = ConsolePlaybackQueue.fromNbt(encoded, 99L);

        assertEquals(queue.entries(), decoded.entries());
        assertEquals(queue.current().entryId(), decoded.current().entryId());
        assertEquals(PlaybackMode.REPEAT_ALL, decoded.mode());
        assertEquals(queue.revision(), decoded.revision());
    }

    @Test
    public void clearingUpNextKeepsCurrentAndPlayedHistoryOnly() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(5L);
        queue.replaceContext(List.of("a", "b", "c"), 1);
        long revision = queue.revision();

        assertTrue(queue.clearUpNext(revision));
        assertEquals(List.of("a", "b"), queue.songIds());
        assertEquals("b", queue.current().songId());
    }

    @Test
    public void directSelectionAndIndexedInsertionKeepStableQueueState() {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(8L);
        queue.replaceContext(List.of("a", "b", "c"), 0);

        assertEquals("c", queue.selectIndex(2).songId());
        QueueEntry inserted = queue.insertAt("x", 2);

        assertEquals(List.of("a", "b", "x", "c"), queue.songIds());
        assertEquals("c", queue.current().songId());
        assertEquals(inserted, queue.entries().get(2));
    }
}
