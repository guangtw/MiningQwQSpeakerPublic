package com.example.client;

import com.example.client.render.FieldSurfaces;
import com.google.gson.JsonParser;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.junit.Test;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class WebScreenDepthInvariantTest {
    @Test public void displayBodyCoversTheEntireFocusPlane() throws Exception {
        String model = Files.readString(Path.of("src/main/resources/assets/miningqwq/field_meshes/block/web_screen.json"));
        Area face = new Area();
        for (var piece : JsonParser.parseString(model).getAsJsonArray()) {
            var box = piece.getAsJsonObject();
            var start = box.getAsJsonArray("from");
            var end = box.getAsJsonArray("to");
            if (start.get(2).getAsDouble() == 0 && box.getAsJsonArray("faces").toString().contains("\"north\"")) {
                double x = start.get(0).getAsDouble(), y = start.get(1).getAsDouble();
                face.add(new Area(new Rectangle2D.Double(x, y, end.get(0).getAsDouble()-x, end.get(1).getAsDouble()-y)));
            }
        }
        assertTrue("every point of the physical 16x16 screen has depth", face.equals(new Area(new Rectangle2D.Double(0,0,16,16))));
    }

    @Test public void nativeBodyAndLiveFaceUseOpaqueWorldDepth() throws Exception {
        var live = FieldSurfaces.display(Identifier.fromNamespaceAndPath("rinku", "test_browser"));
        var body = FieldSurfaces.opaqueMesh();
        for (var layer : new net.minecraft.client.renderer.rendertype.RenderType[]{body, live}) {
            assertSame(RenderPipelines.BEACON_BEAM_OPAQUE, layer.pipeline());
            assertEquals("26.3 uses reversed depth", CompareOp.GREATER_THAN_OR_EQUAL, layer.pipeline().getDepthStencilState().depthTest());
            assertTrue(layer.pipeline().getDepthStencilState().writeDepth());
            assertFalse(layer.hasBlending());
        }
        String renderer = Files.readString(Path.of("src/main/java/com/example/client/render/WebScreenBlockEntityRenderer.java"));
        assertTrue(renderer.contains("float Z = -.501f"));
        assertTrue(renderer.contains("submitCustomGeometry(matrices, FieldSurfaces.display(frame)"));
        assertTrue(renderer.indexOf("resolveWorldDisplayTexture(state.texture)") > renderer.indexOf("void submit("));
        assertTrue(renderer.contains("getTextureIdentifier()"));
        assertFalse(renderer.contains("getTextureID()") || renderer.contains("org.lwjgl.opengl"));
        assertFalse(renderer.contains("release(") || renderer.contains("registerTexture"));
        String structures = Files.readString(Path.of("src/main/java/com/example/client/render/field/FieldInstallations.java"));
        assertTrue(structures.contains("LevelRenderEvents.COLLECT_SUBMITS") && structures.contains("block/web_screen"));
        String mesh = Files.readString(Path.of("src/main/java/com/example/client/render/field/FieldMesh.java"));
        assertTrue(mesh.contains("submitCustomGeometry(matrices, FieldSurfaces.opaqueMesh()"));
        assertFalse(Files.exists(Path.of("src/main/java/com/example/client/render/WebScreenPostRenderer.java")));
        String initializer = Files.readString(Path.of("src/main/java/com/example/client/ClientModInitializer.java"));
        assertFalse(initializer.contains("WebScreenPostRenderer"));
    }
}
