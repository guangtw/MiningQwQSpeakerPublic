package com.example.client.render;

import com.example.block.WebScreenBlock;
import com.example.block.WebScreenBlockEntity;
import com.example.block.WebScreenProjection;
import com.example.client.ClientPerformanceConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.joml.Vector3f;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** Each tile submits an opaque, depth-tested face at the physical position of its display. */
public final class WebScreenBlockEntityRenderer implements BlockEntityRenderer<WebScreenBlockEntity, WebScreenBlockEntityRenderer.State> {
    private static final float Z = -.501f;

    public static final class State extends BlockEntityRenderState {
        Direction facing;
        Identifier texture;
        float[] uv;
    }

    public WebScreenBlockEntityRenderer(BlockEntityRendererProvider.Context context) {}
    @Override public State createRenderState() { return new State(); }

    @Override public void extractRenderState(WebScreenBlockEntity tile, State state, float partialTick, Vec3 eye,
                                              ModelFeatureRenderer.CrumblingOverlay crumbling) {
        BlockEntityRenderer.super.extractRenderState(tile, state, partialTick, eye, crumbling);
        state.facing = tile.getBlockState().getValueOrElse(WebScreenBlock.FACING, Direction.NORTH);
        state.texture = FieldSurfaces.WHITE;
        state.uv = null;
        var origin = tile.resolveClientOriginEntity();
        if (origin == null) return;
        boolean screening = com.example.stagelink.ScreeningClient.assigned(origin.getBlockPos());
        var browser = com.example.stagelink.ScreeningClient.display(origin.getBlockPos());
        if (!screening && !origin.getUrl().isEmpty()) {
            browser = origin.getClientBrowser();
            if (browser == null || tile == origin) browser = origin.getOrCreateBrowser();
            var display = origin.getClientDisplayState();
            if (display == WebScreenBlockEntity.ClientDisplayState.EMPTY
                    || display == WebScreenBlockEntity.ClientDisplayState.CREATING
                    || display == WebScreenBlockEntity.ClientDisplayState.FAILED) return;
        }
        if (browser == null || browser.getRenderer() == null || !browser.getRenderer().isTextureReady()) return;
        int width = Math.max(1, origin.getClusterW()), height = Math.max(1, origin.getClusterH());
        state.uv = WebScreenProjection.coverCroppedCellUv(width, height, Math.clamp(tile.getCellX(), 0, width - 1),
                Math.clamp(tile.getCellY(), 0, height - 1),
                screening ? 16f/9f : origin.getBrowserPixelWidth() / (float) Math.max(1, origin.getBrowserPixelHeight()),
                screening ? com.example.audio.StageAudioResolver.VideoCrop.fullFrame() : origin.getClientVideoCrop());
        state.texture = browser.getRenderer().getTextureIdentifier();
    }

    @Override public void submit(State state, PoseStack matrices, SubmitNodeCollector collector, CameraRenderState camera) {
        matrices.pushPose();
        matrices.translate(.5f, .5f, .5f);
        matrices.rotateDegrees(Axis.YP, 180 - state.facing.toYRot());
        float[] uv = state.uv;
        int tint = uv == null ? 0xff10141e : 0xffffffff;
        // END_EXTRACTION may retire a history texture. Resolve only after the frame has been captured.
        Identifier frame = StagePresentationDelay.get().resolveWorldDisplayTexture(state.texture);
        collector.submitCustomGeometry(matrices, FieldSurfaces.display(frame), (pose, buffer) -> {
            float left = uv == null ? 0 : uv[0], right = uv == null ? 1 : uv[1];
            float bottom = uv == null ? 0 : uv[2], top = uv == null ? 1 : uv[3];
            var normal = pose.transformNormal(0, 0, -1, new Vector3f());
            var position = new Vector3f();
            FieldSurfaces.vertex(buffer, pose.pose().transformPosition(.5f, -.5f, Z, position), tint, left, bottom, normal);
            FieldSurfaces.vertex(buffer, pose.pose().transformPosition(-.5f, -.5f, Z, position), tint, right, bottom, normal);
            FieldSurfaces.vertex(buffer, pose.pose().transformPosition(-.5f, .5f, Z, position), tint, right, top, normal);
            FieldSurfaces.vertex(buffer, pose.pose().transformPosition(.5f, .5f, Z, position), tint, left, top, normal);
        });
        matrices.popPose();
    }

    @Override public int getViewDistance() { return ClientPerformanceConfig.mode().webScreenRenderDistance(); }
}
