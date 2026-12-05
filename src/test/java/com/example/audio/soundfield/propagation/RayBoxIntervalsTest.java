package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class RayBoxIntervalsTest {
    @Test
    public void fullCubeContributesOneBlock() {
        assertEquals(1f, RayBoxIntervals.totalLength(
                new Vec3d(-1, 0.5, 0.5), new Vec3d(2, 0.5, 0.5),
                List.of(new Box(0, 0, 0, 1, 1, 1))), 1e-5f);
    }

    @Test
    public void carpetContributesOnlyItsPhysicalThickness() {
        assertEquals(1f / 16f, RayBoxIntervals.totalLength(
                new Vec3d(0.5, -1, 0.5), new Vec3d(0.5, 2, 0.5),
                List.of(new Box(0, 0, 0, 1, 1f / 16f, 1))), 1e-5f);
    }

    @Test
    public void thinPaneContributesOnlyItsPhysicalWidth() {
        assertEquals(2f / 16f, RayBoxIntervals.totalLength(
                new Vec3d(-1, 0.5, 0.5), new Vec3d(2, 0.5, 0.5),
                List.of(new Box(7f / 16f, 0, 0, 9f / 16f, 1, 1))), 1e-5f);
    }

    @Test
    public void overlappingBoxesAreMergedBeforeSumming() {
        assertEquals(1f, RayBoxIntervals.totalLength(
                new Vec3d(-1, 0.5, 0.5), new Vec3d(2, 0.5, 0.5),
                List.of(
                        new Box(0, 0, 0, 0.75, 1, 1),
                        new Box(0.25, 0, 0, 1, 1, 1))), 1e-5f);
    }

    @Test
    public void missesAndInvalidInputsReturnZero() {
        Box cube = new Box(0, 0, 0, 1, 1, 1);
        assertEquals(0f, RayBoxIntervals.totalLength(
                new Vec3d(-1, 2, 0.5), new Vec3d(2, 2, 0.5), List.of(cube)), 0f);
        assertEquals(0f, RayBoxIntervals.totalLength(Vec3d.ZERO, Vec3d.ZERO, List.of(cube)), 0f);
        assertEquals(0f, RayBoxIntervals.totalLength(
                new Vec3d(Double.NaN, 0, 0), Vec3d.ZERO, List.of(cube)), 0f);
        assertEquals(0f, RayBoxIntervals.totalLength(Vec3d.ZERO, Vec3d.ZERO, null), 0f);
        assertEquals(0f, RayBoxIntervals.totalLength(null, Vec3d.ZERO, List.of(cube)), 0f);
    }
}
