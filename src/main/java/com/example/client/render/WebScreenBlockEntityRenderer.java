package com.example.client.render;

import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import com.example.block.WebScreenBlock;
import com.example.block.WebScreenBlockEntity;
import com.example.client.ClientPerformanceConfig;
import com.example.block.WebScreenProjection;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.client.render.block.entity.BlockEntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;

import java.util.concurrent.atomic.AtomicLong;

/** Draws each browser tile against the depth of its physical screen and surrounding blocks. */
public class WebScreenBlockEntityRenderer implements BlockEntityRenderer<WebScreenBlockEntity> {

    private static final long ERROR_LOG_INTERVAL_MS = 5000L;
    private static final AtomicLong NEXT_ERROR_LOG_AT_MS = new AtomicLong(0L);

    /** 方块前表面（局部 -Z）略前推，防 z-fighting；色与深共用同一 Z */
    private static final float FACE_Z = -0.501f;

    public WebScreenBlockEntityRenderer(BlockEntityRendererFactory.Context context) {
    }

    @Override
    public void render(WebScreenBlockEntity entity, float tickDelta, MatrixStack matrices,
            VertexConsumerProvider vertexConsumers, int light, int overlay) {
        if (entity.getWorld() == null || !entity.getWorld().isClient()) {
            return;
        }

        WebScreenBlockEntity origin;
        try {
            origin = entity.resolveClientOriginEntity();
        } catch (Throwable t) {
            logRenderError("resolve screen origin", t);
            return;
        }

        if (origin == null) {
            return;
        }

        boolean screening = com.example.stagelink.ScreeningClient.assigned(origin.getPos());
        RinkuBrowser browser = com.example.stagelink.ScreeningClient.display(origin.getPos());
        if (!screening && !origin.getUrl().isEmpty()) {
            browser = origin.getClientBrowser();
            if (browser == null || entity == origin) browser = origin.getOrCreateBrowser();
            var state = origin.getClientDisplayState();
            if (state == WebScreenBlockEntity.ClientDisplayState.EMPTY
                    || state == WebScreenBlockEntity.ClientDisplayState.CREATING
                    || state == WebScreenBlockEntity.ClientDisplayState.FAILED) browser = null;
        }
        if (browser == null || browser.getRenderer() == null) {
            renderPlaceholder(entity, matrices, vertexConsumers);
            return;
        }

        int liveTextureId;
        try {
            liveTextureId = browser.getRenderer().getTextureID();
        } catch (Throwable t) {
            logRenderError("read browser texture", t);
            renderPlaceholder(entity, matrices, vertexConsumers);
            return;
        }

        if (liveTextureId <= 0) {
            renderPlaceholder(entity, matrices, vertexConsumers);
            return;
        }

        int glTextureId = StagePresentationDelay.get().resolveWorldDisplayTexture(liveTextureId);

        Direction facing = entity.getCachedState().contains(WebScreenBlock.FACING)
                ? entity.getCachedState().get(WebScreenBlock.FACING)
                : Direction.NORTH;

        int clusterW = Math.max(1, origin.getClusterW());
        int clusterH = Math.max(1, origin.getClusterH());
        int cellX = Math.max(0, Math.min(clusterW - 1, entity.getCellX()));
        int cellY = Math.max(0, Math.min(clusterH - 1, entity.getCellY()));

        float browserAspect = screening ? 16f/9f : origin.getBrowserPixelWidth() / (float) Math.max(1, origin.getBrowserPixelHeight());
        float[] uv = WebScreenProjection.coverCroppedCellUv(clusterW, clusterH, cellX, cellY,
                browserAspect, screening ? com.example.audio.StageAudioResolver.VideoCrop.fullFrame() : origin.getClientVideoCrop());
        float u0 = uv[0];
        float u1 = uv[1];
        float v0 = uv[2];
        float v1 = uv[3];

        boolean pushed = false;
        try {
            matrices.push();
            pushed = true;
            applyFacingTransform(matrices, facing);
            VertexConsumer buffer = vertexConsumers.getBuffer(WebScreenRenderLayer.forTexture(glTextureId));
            renderWorldQuad(matrices, buffer, u0, u1, v0, v1, overlay);
        } catch (Throwable t) {
            logRenderError("draw WebScreen quad", t);
        } finally {
            if (pushed) {
                matrices.pop();
            }
        }
    }

    private static void applyFacingTransform(MatrixStack matrices, Direction facing) {
        matrices.translate(0.5f, 0.5f, 0.5f);
        switch (facing) {
            case NORTH -> {
            }
            case SOUTH -> matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(180.0f));
            case WEST -> matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(90.0f));
            case EAST -> matrices.multiply(RotationAxis.NEGATIVE_Y.rotationDegrees(90.0f));
            default -> {
            }
        }
    }

    private static void renderWorldQuad(MatrixStack matrices, VertexConsumer buffer,
            float u0, float u1, float v0, float v1, int overlay) {
        MatrixStack.Entry entry = matrices.peek();
        Matrix4f pose = entry.getPositionMatrix();
        int packedLight = LightmapTextureManager.MAX_LIGHT_COORDINATE;
        vertex(buffer, entry, pose, 0.5f, -0.5f, FACE_Z, u0, v0, packedLight, overlay);
        vertex(buffer, entry, pose, -0.5f, -0.5f, FACE_Z, u1, v0, packedLight, overlay);
        vertex(buffer, entry, pose, -0.5f, 0.5f, FACE_Z, u1, v1, packedLight, overlay);
        vertex(buffer, entry, pose, 0.5f, 0.5f, FACE_Z, u0, v1, packedLight, overlay);
    }

    private static void vertex(VertexConsumer buffer, MatrixStack.Entry entry, Matrix4f pose,
            float x, float y, float z, float u, float v, int light, int overlay) {
        buffer.vertex(pose, x, y, z)
                .color(255, 255, 255, 255)
                .texture(u, v)
                .overlay(overlay)
                .light(light)
                .normal(entry, 0.0f, 0.0f, -1.0f);
    }

    @Override
    public int getRenderDistance() {
        return ClientPerformanceConfig.mode().webScreenRenderDistance();
    }

    private static void logRenderError(String stage, Throwable throwable) {
        long now = System.currentTimeMillis();
        long next = NEXT_ERROR_LOG_AT_MS.get();
        if (now < next) {
            return;
        }

        if (NEXT_ERROR_LOG_AT_MS.compareAndSet(next, now + ERROR_LOG_INTERVAL_MS)) {
            MiningQwQMod.LOGGER.warn("[WebScreen] {} failed, skipping frame: {}", stage, throwable.toString());
            MiningQwQMod.LOGGER.debug("[WebScreen] {} stack trace", stage, throwable);
        }
    }

    private void renderPlaceholder(WebScreenBlockEntity entity, MatrixStack matrices, VertexConsumerProvider buffers) {
        Direction facing = entity.getCachedState().contains(WebScreenBlock.FACING)
                ? entity.getCachedState().get(WebScreenBlock.FACING)
                : Direction.NORTH;
        boolean pushed = false;
        try {
            matrices.push();
            pushed = true;
            applyFacingTransform(matrices, facing);

            float halfW = 0.5f;
            float halfH = 0.5f;
            float z = FACE_Z;

            var matrix = matrices.peek().getPositionMatrix();
            var buffer = buffers.getBuffer(net.minecraft.client.render.RenderLayer.getEntitySolid(
                    net.minecraft.util.Identifier.ofVanilla("textures/block/white_concrete.png")));
            buffer.vertex(matrix, halfW, -halfH, z).color(16, 20, 30, 255).texture(0, 0)
                    .overlay(net.minecraft.client.render.OverlayTexture.DEFAULT_UV).light(0xF000F0).normal(matrices.peek(), 0, 0, -1);
            buffer.vertex(matrix, -halfW, -halfH, z).color(16, 20, 30, 255).texture(0, 0)
                    .overlay(net.minecraft.client.render.OverlayTexture.DEFAULT_UV).light(0xF000F0).normal(matrices.peek(), 0, 0, -1);
            buffer.vertex(matrix, -halfW, halfH, z).color(16, 20, 30, 255).texture(0, 0)
                    .overlay(net.minecraft.client.render.OverlayTexture.DEFAULT_UV).light(0xF000F0).normal(matrices.peek(), 0, 0, -1);
            buffer.vertex(matrix, halfW, halfH, z).color(16, 20, 30, 255).texture(0, 0)
                    .overlay(net.minecraft.client.render.OverlayTexture.DEFAULT_UV).light(0xF000F0).normal(matrices.peek(), 0, 0, -1);
        } finally {
            if (pushed) {
                matrices.pop();
            }
        }
    }
}
