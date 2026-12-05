package com.example.client.render;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

/** The beacon material displays authored colors and participates in world fog and opaque depth. */
public final class FieldSurfaces {
    public static final Identifier WHITE = Identifier.fromNamespaceAndPath("miningqwq", "textures/field/white.png");
    private FieldSurfaces() {}

    /** Cabinets can contain tens of thousands of faces. Opaque surfaces need no per-quad sorting. */
    public static RenderType opaqueMesh() { return Layers.OPAQUE; }

    private static final class Layers {
        static final RenderType OPAQUE = RenderType.create("miningqwq_field_opaque",
                RenderSetup.builder(RenderPipelines.BEACON_BEAM_OPAQUE).withTexture("Sampler0", WHITE)
                        .withForcedSolidModelPhase().createRenderSetup());
    }
}
