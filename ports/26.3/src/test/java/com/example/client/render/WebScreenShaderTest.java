package com.example.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class WebScreenShaderTest {
    @Test public void shadowPassReceivesCorrectScreenNormalLightAndCroppedUvsOnEveryWall() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var renderer = new WebScreenBlockEntityRenderer(null);
        for (var facing : Direction.Plane.HORIZONTAL) for (boolean live : new boolean[]{false, true}) {
            var state = renderer.createRenderState();
            state.facing = facing;
            state.texture = live ? Identifier.fromNamespaceAndPath("rinku", "quad") : FieldSurfaces.WHITE;
            state.uv = live ? new float[]{.25f, .5f, .75f, .875f} : null;
            var submissions = new AtomicInteger();
            renderer.submit(state, new PoseStack(), IrisTerrainFixture.collector(mesh -> {
                var format = IrisTerrainFixture.FORMAT;
                var bytes = mesh.vertexBuffer();
                assertEquals(4, mesh.drawState().vertexCount());
                for (int corner = 0; corner < 4; corner++) {
                    int base = corner * format.getVertexSize();
                    int normal = base + format.getElement("Normal").offset();
                    assertEquals(facing.getStepX() * 127, bytes.get(normal));
                    assertEquals(0, bytes.get(normal+1));
                    assertEquals(facing.getStepZ() * 127, bytes.get(normal+2));
                    assertEquals(LightCoordsUtil.FULL_BRIGHT, bytes.getInt(base + format.getElement("UV2").offset()));
                    int uv = base + format.getElement("UV0").offset();
                    boolean right = corner == 1 || corner == 2;
                    assertEquals(live ? (right ? .5f : .25f) : (right ? 1 : 0), bytes.getFloat(uv), 0);
                    assertEquals(live ? (corner < 2 ? .75f : .875f) : (corner < 2 ? 0 : 1), bytes.getFloat(uv+4), 0);
                }
                submissions.incrementAndGet();
            }), null);
            assertEquals(1, submissions.get());
        }
    }
}
