package com.example.block;

import net.minecraft.util.math.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Shared line-array hang-pose math. Computes the tilt / arc-displacement matrix for a
 * module from its layer position in the stack, using the fixed curve parameters
 * ({@link LineArraySpeakerBlock#TILT_STEP_DEG}, {@link LineArraySpeakerBlock#CURVE_START_LAYER}).
 * The client-side {@code LineArrayBakedModel} applies this during chunk mesh build.
 *
 * <p>The pose of a module is fully determined by {@code fromTop} (zero-based index counting
 * down from the top of the stack) and horizontal {@code facing}. Blockstate {@code y} rotation
 * is already baked into the variant quads, so the hang transform must use the
 * <strong>local right / local front</strong> axes of that facing — not a hard-coded
 * {@code rotateX}. Otherwise east/west stacks curve sideways like parentheses.
 *
 * <p>Model authored NORTH: grille / front = small-Z (−Z). After facing bake:
 * <ul>
 *   <li>NORTH: front=(0,0,−1), right=(+1,0,0)</li>
 *   <li>SOUTH: front=(0,0,+1), right=(−1,0,0)</li>
 *   <li>EAST:  front=(+1,0,0), right=(0,0,+1)</li>
 *   <li>WEST:  front=(−1,0,0), right=(0,0,−1)</li>
 * </ul>
 * Hang J-curve: pitch around local right by {@code −tilt} (front-down toward audience;
 * sign verified in-game against the baked facing axes), arc along local front by
 * {@code −Σsin}, vertical gap {@code fromTop − Σcos}.
 *
 * <p>This class must not reference any client-only classes (it runs on the server too).
 */
public final class LineArrayPose {
    public static final int TILT_STEP_DEG = 6;
    public static final int CURVE_START_LAYER = 2;
    private LineArrayPose() {
    }

    /** Tilt angle in degrees for the module at {@code fromTop} (capped at 75°). */
    public static float tiltForIndex(int fromTop, int curveStart, float tiltStepDeg) {
        if (fromTop < curveStart || tiltStepDeg <= 0.0f) {
            return 0.0f;
        }
        return Math.min(75.0f, tiltStepDeg * (fromTop - curveStart + 1));
    }

    /**
     * Accumulated arc offset of all modules above {@code fromTop}.
     *
     * @return {@code {dy, forward}} in block units — vertical gap from shortened spans
     *         above, and forward magnitude along local front (audience direction)
     */
    public static float[] accumulateArc(int fromTop, int curveStart, float tiltStepDeg) {
        float sumCos = 0.0f;
        float sumSin = 0.0f;
        for (int i = 0; i < fromTop; i++) {
            float rad = (float) Math.toRadians(tiltForIndex(i, curveStart, tiltStepDeg));
            sumCos += (float) Math.cos(rad);
            sumSin += (float) Math.sin(rad);
        }
        return new float[] { fromTop - sumCos, sumSin };
    }

    /**
     * Unit vector toward the audience / grille after the variant's facing bake.
     */
    public static Vector3f localFront(Direction facing) {
        return switch (facing) {
            case SOUTH -> new Vector3f(0.0f, 0.0f, 1.0f);
            case EAST -> new Vector3f(1.0f, 0.0f, 0.0f);
            case WEST -> new Vector3f(-1.0f, 0.0f, 0.0f);
            default -> new Vector3f(0.0f, 0.0f, -1.0f); // NORTH + fallback
        };
    }

    /**
     * Unit vector along local right (pitch axis) after the variant's facing bake.
     * Right-handed: {@code right × up ≈ −front} for north; pitch around right tips front down.
     */
    public static Vector3f localRight(Direction facing) {
        return switch (facing) {
            case SOUTH -> new Vector3f(-1.0f, 0.0f, 0.0f);
            case EAST -> new Vector3f(0.0f, 0.0f, 1.0f);
            case WEST -> new Vector3f(0.0f, 0.0f, -1.0f);
            default -> new Vector3f(1.0f, 0.0f, 0.0f); // NORTH + fallback
        };
    }

    /**
     * Front-top hinge line anchor in the already facing-baked block space.
     * The coordinate along {@link #localRight(Direction)} is arbitrary because the hinge is a line;
     * the block center keeps the representation symmetric for all four horizontal facings.
     */
    public static Vector3f topFrontHinge(Direction facing) {
        Direction horizontal = facing.getAxis().isHorizontal() ? facing : Direction.NORTH;
        Vector3f front = localFront(horizontal);
        return new Vector3f(0.5f + front.x * 0.5f, 1.0f, 0.5f + front.z * 0.5f);
    }

    /**
     * Delta transform for tilted modules in FRAPI block space (0..1). The base model is the
     * already facing-rotated blockstate variant; this only adds hang pitch + arc.
     *
     * @param facing horizontal facing of the cabinet (must match the baked variant)
     */
    public static Matrix4f deltaMatrix(int fromTop, int curveStart, float tiltStepDeg, Direction facing) {
        float ownTiltDeg = tiltForIndex(fromTop, curveStart, tiltStepDeg);
        float[] arc = accumulateArc(fromTop, curveStart, tiltStepDeg);
        float dy = arc[0];
        float forward = arc[1];

        if (Math.abs(ownTiltDeg) <= 0.01f && Math.abs(dy) <= 0.01f && Math.abs(forward) <= 0.01f) {
            return new Matrix4f();
        }

        Direction horizontal = facing.getAxis().isHorizontal() ? facing : Direction.NORTH;
        Vector3f right = localRight(horizontal);
        Vector3f front = localFront(horizontal);
        Vector3f hinge = topFrontHinge(horizontal);

        Matrix4f m = new Matrix4f();
        // JOML post-multiplies transforms: put the accumulated world/block-space arc first so
        // it is applied after the cabinet's own hinge rotation.
        m.translate(front.x * -forward, dy, front.z * -forward);
        // Pivot about the facing-rotated front-top hinge, pitch around local right → front-down.
        // Negative tilt: positive local-right rotation tips the grille upward (verified wrong
        // in-game); flip both pitch and arc so the hang J-curve aims at the audience.
        m.translate(hinge.x, hinge.y, hinge.z);
        m.rotate((float) Math.toRadians(-ownTiltDeg), right.x, right.y, right.z);
        m.translate(-hinge.x, -hinge.y, -hinge.z);
        return m;
    }
}
