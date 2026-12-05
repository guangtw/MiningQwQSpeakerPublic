package com.example.client;

import org.junit.Test;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;


import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WebScreenDepthInvariantTest {

    @Test
    public void solidBlockModelOwnsFocusDepthAndLiveContentRendersInWorldWithOcclusion() throws Exception {
        String model = Files.readString(Path.of(
                "src/main/resources/assets/miningqwq/field_meshes/block/web_screen.json"), StandardCharsets.UTF_8);
        String renderer = Files.readString(Path.of(
                "src/main/java/com/example/client/render/WebScreenBlockEntityRenderer.java"), StandardCharsets.UTF_8);
        String layer = Files.readString(Path.of(
                "src/main/java/com/example/client/render/WebScreenRenderLayer.java"), StandardCharsets.UTF_8);
        String initializer = Files.readString(Path.of(
                "src/main/java/com/example/client/ClientModInitializer.java"), StandardCharsets.UTF_8);
        String installations = Files.readString(Path.of(
                "src/main/java/com/example/client/render/field/FieldInstallations.java"));
        String surface = Files.readString(Path.of("src/main/java/com/example/client/render/field/FieldMesh.java"));
        assertTrue("physical display is submitted before entity content",
                installations.contains("WorldRenderEvents.BEFORE_ENTITIES"));
        assertTrue("physical surface writes color and depth", surface.contains("ALL_MASK.startDrawing()"));
        double frontArea = 0;
        for (var piece : JsonParser.parseString(model).getAsJsonArray()) {
            var box = piece.getAsJsonObject();
            var from = box.getAsJsonArray("from");
            var to = box.getAsJsonArray("to");
            if (from.get(2).getAsDouble() == 0 && box.getAsJsonArray("faces").toString().contains("north")) {
                frontArea += (to.get(0).getAsDouble()-from.get(0).getAsDouble()) *
                        (to.get(1).getAsDouble()-from.get(1).getAsDouble());
            }
        }
        org.junit.Assert.assertEquals("complete 16x16 opaque focus surface at z=0",256,frontArea,0.00001);
        assertTrue("CEF color quad must remain just in front of the model focus surface",
                renderer.contains("private static final float FACE_Z = -0.501f"));
        assertTrue("live content stays in the world block entity buffer",
                renderer.contains("vertexConsumers.getBuffer(WebScreenRenderLayer.forTexture(glTextureId))"));
        assertTrue("the layer depth-tests against opaque geometry",
                layer.contains(".depthTest(RenderPhase.LEQUAL_DEPTH_TEST)"));
        assertTrue("the layer borrows the browser texture at draw time",
                layer.contains("RenderSystem.setShaderTexture(0, textureId)"));
        assertFalse("the layer does not take ownership of the browser texture",
                layer.contains("registerTexture") || layer.contains("deleteTexture"));
        assertFalse("delayed post-Iris overlay cannot keep world attachment or occlusion",
                Files.exists(Path.of("src/main/java/com/example/client/render/WebScreenPostRenderer.java")));
        assertFalse("live CEF pixels must not be queued for a later END overlay",
                renderer.contains("WebScreenPostRenderer"));
        assertFalse("client init must not register a world-END screen blit",
                initializer.contains("WebScreenPostRenderer"));
        assertFalse("late BER black depth prepass is invisible to some Iris DoF pipelines",
                renderer.contains("ShaderProgramKeys.POSITION_COLOR")
                        && renderer.contains("depthBuffer"));
    }
}
