package com.example.audio.soundfield.propagation;

import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.RadiatorState;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import static com.example.audio.soundfield.propagation.AcousticMaterial.Family.HARD_STONE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SourceArrivalTest {
    @Test
    public void copyPreservesImmutableOcclusionPath() {
        SourceArrival source = new SourceArrival();
        source.occlusionPath = new OcclusionPath(
                true, 1f, 0.8f, 1.3f, 0.7f, 0.1f, HARD_STONE);
        SourceArrival copy = new SourceArrival();

        copy.copyFrom(source);

        assertEquals(source.occlusionPath, copy.occlusionPath);
    }

    @Test
    public void geometricFallbackPublishesFiniteClearPath() {
        ListenerState listener = new ListenerState();
        listener.set(0.5, 1.5, 0.5, 0f, 0f);
        RadiatorState radiator = new RadiatorState(new BlockPos(8, 1, 0));

        SourceArrival arrival = DirectPathSolver.solveGeometric(listener, radiator);

        assertTrue(arrival.valid);
        assertTrue(Float.isFinite(arrival.directGain));
        assertEquals(1f, arrival.directHf, 0f);
        assertEquals(OcclusionPath.clear(), arrival.occlusionPath);
        assertFalse(arrival.occlusionPath.occluded());
    }
}
