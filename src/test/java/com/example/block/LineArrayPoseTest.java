package com.example.block;

import net.minecraft.util.math.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LineArrayPoseTest {
    private static final float EPSILON = 0.0001f;
    private static final int CURVE_START = 2;
    private static final float TILT_STEP = 6.0f;

    @Test
    public void topFrontHingeReceivesOnlyAccumulatedArcForEveryFacing() {
        int layer = 5;
        float[] arc = LineArrayPose.accumulateArc(layer, CURVE_START, TILT_STEP);

        for (Direction facing : Direction.Type.HORIZONTAL) {
            Vector3f front = LineArrayPose.localFront(facing);
            Vector3f hinge = LineArrayPose.topFrontHinge(facing);
            Vector3f actual = new Vector3f(hinge).mulPosition(
                    LineArrayPose.deltaMatrix(layer, CURVE_START, TILT_STEP, facing));

            assertVectorEquals(new Vector3f(hinge)
                    .add(front.x * -arc[1], arc[0], front.z * -arc[1]), actual);
        }
    }

    @Test
    public void adjacentCabinetsMeetAtFrontHingeForEveryFacing() {
        for (Direction facing : Direction.Type.HORIZONTAL) {
            for (int layer = 0; layer < 6; layer++) {
                Matrix4f upperPose = LineArrayPose.deltaMatrix(
                        layer, CURVE_START, TILT_STEP, facing);
                Matrix4f lowerPose = LineArrayPose.deltaMatrix(
                        layer + 1, CURVE_START, TILT_STEP, facing);
                Vector3f topHinge = LineArrayPose.topFrontHinge(facing);

                Vector3f upperBottom = new Vector3f(topHinge.x, 0.0f, topHinge.z)
                        .mulPosition(upperPose)
                        .add(0.0f, -layer, 0.0f);
                Vector3f lowerTop = new Vector3f(topHinge)
                        .mulPosition(lowerPose)
                        .add(0.0f, -(layer + 1), 0.0f);

                assertVectorEquals(upperBottom, lowerTop);
            }
        }
    }

    private static void assertVectorEquals(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, EPSILON);
        assertEquals(expected.y, actual.y, EPSILON);
        assertEquals(expected.z, actual.z, EPSILON);
    }
}
