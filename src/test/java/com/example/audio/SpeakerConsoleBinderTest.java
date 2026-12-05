package com.example.audio;

import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SpeakerConsoleBinderTest {

    @Test
    public void nearbySpeakersStayWithTheirOwnConsoleAcrossEightyBlocks() {
        BlockPos consoleA = new BlockPos(0, 64, 0);
        BlockPos consoleB = new BlockPos(80, 64, 0);
        BlockPos speakerA = new BlockPos(2, 64, 1);
        BlockPos speakerB = new BlockPos(78, 64, 1);
        List<SpeakerConsoleBinder.Candidate> consoles = List.of(
                new SpeakerConsoleBinder.Candidate(consoleA, 1L),
                new SpeakerConsoleBinder.Candidate(consoleB, 2L));

        assertEquals(consoleA, SpeakerConsoleBinder.pickNearest(speakerA, consoles));
        assertEquals(consoleB, SpeakerConsoleBinder.pickNearest(speakerB, consoles));
    }

    @Test
    public void midpointTieBreaksByPlacementOrderThenPosition() {
        BlockPos consoleA = new BlockPos(0, 64, 0);
        BlockPos consoleB = new BlockPos(10, 64, 0);
        BlockPos midpoint = new BlockPos(5, 70, 0);
        List<SpeakerConsoleBinder.Candidate> laterFirst = List.of(
                new SpeakerConsoleBinder.Candidate(consoleB, 9L),
                new SpeakerConsoleBinder.Candidate(consoleA, 3L));

        assertEquals(consoleA, SpeakerConsoleBinder.pickNearest(midpoint, laterFirst));

        List<SpeakerConsoleBinder.Candidate> sameOrder = List.of(
                new SpeakerConsoleBinder.Candidate(consoleB, 1L),
                new SpeakerConsoleBinder.Candidate(consoleA, 1L));
        assertEquals(consoleA, SpeakerConsoleBinder.pickNearest(midpoint, sameOrder));
    }

    @Test
    public void nearestConsoleOwnsTheSpeakerEvenWhenItIsIdle() {
        BlockPos nearest = new BlockPos(0, 64, 0);
        BlockPos farther = new BlockPos(40, 64, 0);
        BlockPos speaker = new BlockPos(1, 64, 0);
        List<SpeakerConsoleBinder.Candidate> consoles = List.of(
                new SpeakerConsoleBinder.Candidate(nearest, 1L),
                new SpeakerConsoleBinder.Candidate(farther, 2L));

        assertEquals(nearest, SpeakerConsoleBinder.pickNearest(speaker, consoles));
    }

    @Test
    public void emptyConsoleListYieldsNoOwner() {
        assertNull(SpeakerConsoleBinder.pickNearest(BlockPos.ORIGIN, List.of()));
    }
}
