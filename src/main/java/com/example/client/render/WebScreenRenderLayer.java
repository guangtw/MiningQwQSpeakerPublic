package com.example.client.render;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderPhase;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;

/** Binds the browser's live texture at buffer submission time. The browser owns the GL object. */
final class WebScreenRenderLayer {
    private static final LoadingCache<Integer, RenderLayer> LAYERS = CacheBuilder.newBuilder()
            .maximumSize(128)
            .build(CacheLoader.from(WebScreenRenderLayer::create));

    private WebScreenRenderLayer() {
    }

    static RenderLayer forTexture(int textureId) {
        return LAYERS.getUnchecked(textureId);
    }

    private static RenderLayer create(int textureId) {
        RenderPhase.TextureBase texture = new RenderPhase.TextureBase(
                () -> RenderSystem.setShaderTexture(0, textureId),
                () -> RenderSystem.setShaderTexture(0, 0));
        var state = RenderLayer.MultiPhaseParameters.builder()
                .program(RenderPhase.ENTITY_TRANSLUCENT_PROGRAM)
                .texture(texture)
                .transparency(RenderPhase.TRANSLUCENT_TRANSPARENCY)
                .depthTest(RenderPhase.LEQUAL_DEPTH_TEST)
                .cull(RenderPhase.DISABLE_CULLING)
                .lightmap(RenderPhase.ENABLE_LIGHTMAP)
                .overlay(RenderPhase.ENABLE_OVERLAY_COLOR)
                .build(false);
        return RenderLayer.of("miningqwq_web_screen", VertexFormats.POSITION_COLOR_TEXTURE_OVERLAY_LIGHT_NORMAL,
                VertexFormat.DrawMode.QUADS, 1536, false, true, state);
    }
}
