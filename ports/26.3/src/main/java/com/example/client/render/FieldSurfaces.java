package com.example.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Vector3fc;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import java.util.LinkedHashMap;

/** The beacon material displays authored colors and participates in world fog and opaque depth. */
public final class FieldSurfaces {
    public static final Identifier WHITE = Identifier.fromNamespaceAndPath("miningqwq", "textures/field/white.png");
    private FieldSurfaces() {}
    // Rinku gives each replacement browser a unique id. Vanilla memoizes beacon types indefinitely.
    private static final LinkedHashMap<Identifier, RenderType> DISPLAYS = new LinkedHashMap<>(32, .75f, true);

    public static RenderType display(Identifier texture) {
        if (texture.equals(WHITE)) return opaqueMesh();
        var layer = DISPLAYS.get(texture);
        if (layer != null) return layer;
        if (DISPLAYS.size() == 32) DISPLAYS.pollFirstEntry();
        layer = RenderType.create("miningqwq_display", RenderSetup.builder(RenderPipelines.BEACON_BEAM_OPAQUE)
                .withTexture("Sampler0", texture).withForcedSolidModelPhase().createRenderSetup());
        DISPLAYS.put(texture, layer);
        return layer;
    }


    /** Shader packs extend the beacon BLOCK format with a normal and derive tangents from each quad's UVs. */
    public static void vertex(VertexConsumer out, Vector3fc position, int color, float u, float v, Vector3fc normal) {
        out.addVertex(position.x(), position.y(), position.z(), color, u, v, OverlayTexture.NO_OVERLAY,
                LightCoordsUtil.FULL_BRIGHT, normal.x(), normal.y(), normal.z());
    }

    /** Cabinets can contain tens of thousands of faces. Opaque surfaces need no per-quad sorting. */
    public static RenderType opaqueMesh() { return Layers.OPAQUE; }

    private static final class Layers {
        static final RenderType OPAQUE = RenderType.create("miningqwq_field_opaque",
                RenderSetup.builder(RenderPipelines.BEACON_BEAM_OPAQUE).withTexture("Sampler0", WHITE)
                        .withForcedSolidModelPhase().createRenderSetup());
    }
}
