package com.example.client;

import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.debug.RayDebugFlags;
import com.example.audio.soundfield.debug.RayDebugSegment;
import com.example.audio.soundfield.debug.RayDebugSnapshot;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Draw the immutable acoustic-ray snapshot in its corresponding camera frame. */
public final class SoundfieldRayDebugRenderer {
    private static final RenderStateDataKey<RayDebugSnapshot> RAYS = RenderStateDataKey.create();
    private SoundfieldRayDebugRenderer() {}

    public static void register() {
        LevelExtractionEvents.END_EXTRACTION.register(ctx -> {
            var level = ctx.levelState();
            var snapshot = RayDebugFlags.isEnabled() ? SoundfieldEngine.get().rayDebugSnapshot() : null;
            if (snapshot != null || level.getData(RAYS) != null) level.setData(RAYS, snapshot);
        });
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            var snap = ctx.levelState().getData(RAYS);
            if (snap == null || snap.size() == 0) return;
            var cam = ctx.levelState().cameraRenderState.pos;
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), RenderTypes.LINES_TRANSLUCENT,
                    (entry, lines) -> drawSnapshot(snap, cam, entry, lines));
        });
    }

    static void drawSnapshot(RayDebugSnapshot snapshot, Vec3 camera, PoseStack.Pose entry, VertexConsumer lines) {
        for (var seg : snapshot.segments()) {
            drawLine(lines, entry.pose(), entry,
                    (float)(seg.x0()-camera.x), (float)(seg.y0()-camera.y), (float)(seg.z0()-camera.z),
                    (float)(seg.x1()-camera.x), (float)(seg.y1()-camera.y), (float)(seg.z1()-camera.z),
                    colorFor(seg));
        }
    }

    private static int colorFor(RayDebugSegment seg) {
        if (seg.kind() == RayDebugSegment.Kind.DIRECT) return seg.occluded() ? 0xf2ff4f4f : 0xf23fff7f;
        int bounce = Math.max(0, seg.bounce());
        int rgb = bounce == 0 ? 0x3fd8ff : bounce == 1 ? 0x8c72ff : 0xff8c33;
        float alpha = seg.hit() ? (seg.visualPass() ? .35f : .65f) : (seg.visualPass() ? .12f : .22f);
        if (bounce >= 2) alpha *= .9f;
        return ((int)(alpha * 255) << 24) | rgb;
    }

    private static void drawLine(VertexConsumer lines, Matrix4f mat,
            PoseStack.Pose entry,
            float x0, float y0, float z0, float x1, float y1, float z1,
            int argb) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6f ? dx / len : 0f;
        float ny = len > 1e-6f ? dy / len : 1f;
        float nz = len > 1e-6f ? dz / len : 0f;
        lines.addVertex(mat, x0, y0, z0).setColor(argb).setNormal(entry, nx, ny, nz).setLineWidth(1.5f);
        lines.addVertex(mat, x1, y1, z1).setColor(argb).setNormal(entry, nx, ny, nz).setLineWidth(1.5f);
    }
}
