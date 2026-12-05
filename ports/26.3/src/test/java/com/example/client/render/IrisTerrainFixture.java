package com.example.client.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;

import java.lang.reflect.Proxy;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;

/** Iris 1.11.7 world/hand BLOCK replacement. Iris's mixin writes the four shader-specific attributes. */
public final class IrisTerrainFixture {
    public static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("UV2", GpuFormat.RG16_SINT)
            .addAttribute("Normal", GpuFormat.RGBA8_SNORM)
            .addAttribute("mc_Entity", GpuFormat.RG16_SINT)
            .addAttribute("mc_midTexCoord", GpuFormat.RG32_FLOAT)
            .addAttribute("at_tangent", GpuFormat.RGBA8_SNORM)
            .addAttribute("at_midBlock", GpuFormat.RGBA8_SNORM).build();

    private IrisTerrainFixture() {}

    public static SubmitNodeCollector collector(Consumer<MeshData> inspect) {
        return (SubmitNodeCollector) Proxy.newProxyInstance(IrisTerrainFixture.class.getClassLoader(),
                new Class<?>[]{SubmitNodeCollector.class}, (proxy, method, args) -> {
                    assertEquals("submitCustomGeometry", method.getName());
                    var draw = (SubmitNodeCollector.CustomGeometryRenderer) args[2];
                    try (var storage = new ByteBufferBuilder(4096)) {
                        var buffer = new BufferBuilder(storage, ((RenderType) args[1]).primitiveTopology(), FORMAT);
                        draw.render(((PoseStack)args[0]).last(), buffer);
                        try (var mesh = buffer.buildOrThrow()) {
                            inspect.accept(mesh);
                        }
                    }
                    return null;
                });
    }
}
