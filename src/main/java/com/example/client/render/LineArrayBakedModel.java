package com.example.client.render;

import com.example.block.LineArrayPose;
import com.example.block.LineArraySpeakerBlock;
import net.fabricmc.fabric.api.renderer.v1.Renderer;
import net.fabricmc.fabric.api.renderer.v1.material.MaterialFinder;
import net.fabricmc.fabric.api.renderer.v1.material.RenderMaterial;
import net.fabricmc.fabric.api.renderer.v1.material.ShadeMode;
import net.fabricmc.fabric.api.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.renderer.v1.model.FabricBakedModel;
import net.fabricmc.fabric.api.renderer.v1.model.ModelHelper;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.render.model.json.ModelTransformation;
import net.minecraft.client.texture.Sprite;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.BlockRenderView;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Chunk-baked FRAPI model for a tilted line-array cabinet (Scheme B).
 *
 * <p>The pose (tilt about the top edge + arc displacement, model-space) is read from the
 * blockstate {@code LAYER} variant at chunk-mesh-build time and applied via the official
 * {@link QuadEmitter} transform stack ({@code pushTransform} + {@code fromVanilla}). Because
 * {@code emitBlockQuads} runs during chunk mesh building — when the atlas is initialized and
 * the real blockstate is available — there is no atlas dependency and no hand-written vertex
 * format.
 *
 * <p>{@link #isVanillaAdapter()} returns {@code false} so the renderer calls
 * {@link #emitBlockQuads}; {@link #getQuads} delegates to the base model for item rendering.
 */
public class LineArrayBakedModel implements BakedModel, FabricBakedModel {
    /** Delegate vanilla model (the variant's own baked, blockstate-y-rotated model). */
    private final BakedModel base;

    public LineArrayBakedModel(BakedModel base) {
        this.base = base;
    }

    // ------------------------------------------------------------------
    // FabricBakedModel
    // ------------------------------------------------------------------

    @Override
    public boolean isVanillaAdapter() {
        // false → renderer must call emitBlockQuads (per-variant pose path).
        return false;
    }

    @Override
    public void emitBlockQuads(QuadEmitter emitter, BlockRenderView blockView, BlockState state, BlockPos pos,
            Supplier<Random> randomSupplier, Predicate<Direction> cullTest) {
        Matrix4f pose = resolvePose(state);
        if (pose == null) {
            // Upright / pre-curve module — emit identically to vanilla.
            emitVanilla(emitter, state, cullTest, randomSupplier);
            return;
        }

        final Matrix4f matrix = pose;
        emitter.pushTransform(quad -> {
            applyPose(matrix, quad);
            return true;
        });
        try {
            emitVanilla(emitter, state, cullTest, randomSupplier);
        } finally {
            emitter.popTransform();
        }
    }

    /**
     * Emit the delegate model's quads with a standard AO material.
     *
     * <p>Cull polarity matches {@code VanillaModelEncoder}: {@code cullTest.test(face) == true}
     * means the face <em>will</em> be culled and the whole face list can be skipped. The previous
     * inverted test dropped every non-culled face, which made all {@code layer>0} cabinets invisible.
     */
    private void emitVanilla(QuadEmitter emitter, BlockState state, Predicate<Direction> cullTest,
            Supplier<Random> randomSupplier) {
        RenderMaterial material = standardMaterial();
        // Mirror VanillaModelEncoder: re-seed per face list (vanilla convention).
        for (int faceIndex = 0; faceIndex <= ModelHelper.NULL_FACE_ID; faceIndex++) {
            Direction face = ModelHelper.faceFromIndex(faceIndex);
            if (cullTest != null && cullTest.test(face)) {
                continue;
            }
            List<BakedQuad> quads = base.getQuads(state, face, randomSupplier.get());
            for (BakedQuad quad : quads) {
                emitter.fromVanilla(quad, material, face);
                emitter.emit();
            }
        }
    }

    // ------------------------------------------------------------------
    // Pose resolution
    // ------------------------------------------------------------------

    /**
     * Resolve this variant's pose from the blockstate. Returns {@code null} when the module
     * is upright (identity pose) — the transform stack is skipped in that case.
     *
     * <p>Must pass {@link LineArraySpeakerBlock#FACING}: the base model already has the
     * blockstate {@code y} rotation baked in, so hang pitch/arc are applied around that
     * facing's local right/front axes (not a hard-coded {@code rotateX}).
     */
    private static Matrix4f resolvePose(BlockState state) {
        if (!state.contains(LineArraySpeakerBlock.LAYER)) {
            return null;
        }
        int layer = state.get(LineArraySpeakerBlock.LAYER);
        // Pre-curve modules (layer 0..CURVE_START-1) are upright with zero arc.
        float tilt = LineArrayPose.tiltForIndex(layer,
                LineArraySpeakerBlock.CURVE_START_LAYER, LineArraySpeakerBlock.TILT_STEP_DEG);
        float[] arc = LineArrayPose.accumulateArc(layer,
                LineArraySpeakerBlock.CURVE_START_LAYER, LineArraySpeakerBlock.TILT_STEP_DEG);
        if (Math.abs(tilt) <= 0.01f && Math.abs(arc[0]) <= 0.01f && Math.abs(arc[1]) <= 0.01f) {
            return null;
        }
        Direction facing = state.contains(LineArraySpeakerBlock.FACING)
                ? state.get(LineArraySpeakerBlock.FACING)
                : Direction.NORTH;
        return LineArrayPose.deltaMatrix(layer,
                LineArraySpeakerBlock.CURVE_START_LAYER, LineArraySpeakerBlock.TILT_STEP_DEG, facing);
    }

    // ------------------------------------------------------------------
    // Quad transformation
    // ------------------------------------------------------------------

    /** Apply the pose to a quad in place (official FRAPI vertex API). */
    private static void applyPose(Matrix4f pose, MutableQuadView quad) {
        Matrix3f normalMatrix = pose.normal(new Matrix3f());
        for (int i = 0; i < 4; i++) {
            Vector3f v = quad.copyPos(i, new Vector3f());
            v.mulPosition(pose);
            quad.pos(i, v);
            if (quad.hasNormal(i)) {
                Vector3f n = quad.copyNormal(i, new Vector3f());
                n.mul(normalMatrix);
                quad.normal(i, n);
            }
        }
    }

    // ------------------------------------------------------------------
    // Vanilla BakedModel delegation (item rendering / misc)
    // ------------------------------------------------------------------

    @Override
    public List<BakedQuad> getQuads(BlockState state, Direction face, Random random) {
        // Item / blockstate rendering path: no per-block pose; delegate to vanilla.
        return base.getQuads(state, face, random);
    }

    @Override
    public boolean useAmbientOcclusion() {
        return base.useAmbientOcclusion();
    }

    @Override
    public boolean hasDepth() {
        return base.hasDepth();
    }

    @Override
    public boolean isSideLit() {
        return base.isSideLit();
    }

    @Override
    public Sprite getParticleSprite() {
        return base.getParticleSprite();
    }

    @Override
    public ModelTransformation getTransformation() {
        return base.getTransformation();
    }

    // ------------------------------------------------------------------
    // Material
    // ------------------------------------------------------------------

    private static volatile RenderMaterial material;

    private static RenderMaterial standardMaterial() {
        RenderMaterial m = material;
        if (m == null) {
            synchronized (LineArrayBakedModel.class) {
                m = material;
                if (m == null) {
                    Renderer renderer = Renderer.get();
                    MaterialFinder finder = renderer.materialFinder();
                    finder.shadeMode(ShadeMode.VANILLA);
                    finder.ambientOcclusion(TriState.DEFAULT);
                    m = finder.find();
                    material = m;
                }
            }
        }
        return m;
    }
}
