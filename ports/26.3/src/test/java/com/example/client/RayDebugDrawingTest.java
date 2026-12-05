package com.example.client;

import com.example.audio.soundfield.debug.RayDebugSegment;
import com.example.audio.soundfield.debug.RayDebugSnapshot;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import java.nio.ByteOrder;
import java.util.List;

import static org.junit.Assert.*;

public class RayDebugDrawingTest {
    @Test public void nativeLinesPreserveCameraRelativePositionDirectionAndAcousticPalette() {
        // Subtract in double precision before writing vertex floats, including at the world border.
        double x = 29000000.25;
        var snapshot = new RayDebugSnapshot(x, 5, 10, List.of(
                RayDebugSegment.direct(x, 5, 10, x+1, 5, 10, false),
                RayDebugSegment.direct(x, 5, 10, x, 5, 10, true),
                RayDebugSegment.ambient(x, 5, 10, x+1, 5, 10, 0, true, false),
                RayDebugSegment.ambient(x, 5, 10, x+1, 5, 10, 1, false, true),
                RayDebugSegment.ambient(x, 5, 10, x+1, 5, 10, 3, true, true)), 1L);
        var layer = RenderTypes.LINES_TRANSLUCENT;
        var format = layer.format();
        int colors[] = {0xf23fff7f, 0xf2ff4f4f, 0xa53fd8ff, 0x1e8c72ff, 0x50ff8c33};
        try (var storage = new ByteBufferBuilder(4096)) {
            var builder = new BufferBuilder(storage, layer.primitiveTopology(), format);
            SoundfieldRayDebugRenderer.drawSnapshot(snapshot, new Vec3(x-.25, 4, 8), new PoseStack().last(), builder);
            try (var mesh = builder.buildOrThrow()) {
                var bytes = mesh.vertexBuffer().order(ByteOrder.nativeOrder());
                int perRay = mesh.drawState().vertexCount() / colors.length;
                assertEquals(4, perRay); // Vanilla expands both endpoints before rasterizing the line.
                for (int ray = 0; ray < colors.length; ray++) for (int vertex = 0; vertex < perRay; vertex++) {
                    int base = (ray * perRay + vertex) * format.getVertexSize();
                    int position = base + format.getElement("Position").offset();
                    assertEquals(vertex < 2 || ray == 1 ? .25f : 1.25f, bytes.getFloat(position), 0);
                    assertEquals(1f, bytes.getFloat(position+4), 0);
                    assertEquals(2f, bytes.getFloat(position+8), 0);
                    int color = base + format.getElement("Color").offset();
                    int expected = colors[ray];
                    assertArrayEquals(new byte[]{(byte)(expected>>>16), (byte)(expected>>>8), (byte)expected, (byte)(expected>>>24)},
                            new byte[]{bytes.get(color), bytes.get(color+1), bytes.get(color+2), bytes.get(color+3)});
                    int normal = base + format.getElement("Normal").offset();
                    assertEquals(ray == 1 ? 0 : 127, bytes.get(normal));
                    assertEquals(ray == 1 ? 127 : 0, bytes.get(normal+1));
                    assertEquals(0, bytes.get(normal+2));
                    assertEquals(1.5f, bytes.getFloat(base + format.getElement("LineWidth").offset()), 0);
                }
            }
        }
    }
}
