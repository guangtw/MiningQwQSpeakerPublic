package com.example.client.render.field;

import com.example.client.render.IrisTerrainFixture;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class WireCoverageProjectionTest {
    @Test public void filteredWiresReturnToTheirPhysicalDepthOnBothClipConventions() {
        float[] wire = {-.01f,-1,0, .01f,-1,0, .01f,1,0, -.01f,1,0};
        for (boolean zeroToOne : new boolean[]{false, true}) {
            // Vanilla uses reversed depth (far is passed as the perspective near argument).
            var projection = new Matrix4f().setPerspective((float)Math.toRadians(70), 16f/9f, 192f, .05f, zeroToOne);
            var wirePose = new Matrix4f().translation(0, 0, -8);
            var filter = new WireCoverage(projection, wirePose, 1920, 1080, zeroToOne);
            assertTrue(filter.inFront(wire, .001f));
            assertFalse("hardware must clip geometry crossing the near plane",
                    new WireCoverage(projection, new Matrix4f().translation(0,0,-.025f), 1920,1080,zeroToOne)
                            .inFront(wire, .001f));
            for (var format : List.of(DefaultVertexFormat.BLOCK, IrisTerrainFixture.FORMAT)) {
                try (var storage = new ByteBufferBuilder(1024)) {
                    var buffer = new BufferBuilder(storage, PrimitiveTopology.QUADS, format);
                    filter.draw(wire, false, 0x121212, buffer, new Vector3f(0, 0, 1));
                    try (var data = buffer.buildOrThrow()) {
                        assertEquals("three bands implement the one-pixel filter", 12, data.drawState().vertexCount());
                        var bytes = data.vertexBuffer();
                        int stride = bytes.remaining()/12;
                        for (int i=0; i<12; i++) {
                            float x = bytes.getFloat(i*stride), y = bytes.getFloat(i*stride+4), z = bytes.getFloat(i*stride+8);
                            if (format == IrisTerrainFixture.FORMAT) {
                                int normal = i * stride + format.getElement("Normal").offset();
                                assertEquals(127, bytes.get(normal+2));
                            }
                            assertTrue(Float.isFinite(x) && Math.abs(x) < .04f);
                            assertEquals(1f, Math.abs(y), .0001f);
                            assertEquals("filtered wire must still depth-test against the cabinet", -8f, z, .001f);
                        }
                    }
                }
            }
        }
    }
}
