package com.example.client.render.field;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.rendertype.RenderType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** The public mod has no mandatory dependency on Iris. All internal ABI use is confined here. */
final class IrisCabinetCompatibility {
    private final VertexFormat terrain;
    private final Field extended, blockEntities;
    private final RenderType blockEntityLayer;

    static IrisCabinetCompatibility find(RenderType layer) {
        var iris = FabricLoader.getInstance().getModContainer("iris");
        if (iris.isEmpty()) return null;
        String version = iris.get().getMetadata().getVersion().getFriendlyString().split("\\+", 2)[0];
        if (!version.equals("1.11.7")) return null;
        try {
            Class<?> formats = Class.forName("net.irisshaders.iris.vertices.IrisVertexFormats");
            var terrain = (VertexFormat) formats.getField("TERRAIN").get(null);
            if (!matchesLayout(terrain)) return null;
            Class<?> state = Class.forName("net.irisshaders.iris.vertices.ImmediateState");
            Class<?> wrapper = Class.forName("net.irisshaders.iris.layer.RenderingWrapper");
            Class<?> shard = Class.forName("net.irisshaders.iris.layer.BlockEntityRenderStateShard");
            Class<?> outer = Class.forName("net.irisshaders.iris.layer.OuterWrappedRenderType");
            Method wrap = outer.getMethod("wrapExactlyOnce", String.class, RenderType.class, wrapper);
            var wrapped = (RenderType) wrap.invoke(null, "miningqwq_field", layer, shard.getField("INSTANCE").get(null));
            return new IrisCabinetCompatibility(terrain, state.getField("renderWithExtendedVertexFormat"),
                    state.getField("isRenderingBEs"), wrapped);
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            return null;
        }
    }

    private IrisCabinetCompatibility(VertexFormat terrain, Field extended, Field blockEntities, RenderType layer) {
        this.terrain = terrain;
        this.extended = extended;
        this.blockEntities = blockEntities;
        this.blockEntityLayer = layer;
    }

    static boolean matchesLayout(VertexFormat format) {
        if (format.getVertexSize() != 52 || format.getElements().size() != 9) return false;
        var names = List.of("Position","Color","UV0","UV2","Normal","mc_Entity","mc_midTexCoord","at_tangent","at_midBlock");
        var types = List.of(GpuFormat.RGB32_FLOAT, GpuFormat.RGBA8_UNORM, GpuFormat.RG32_FLOAT, GpuFormat.RG16_SINT,
                GpuFormat.RGBA8_SNORM, GpuFormat.RG16_SINT, GpuFormat.RG32_FLOAT, GpuFormat.RGBA8_SNORM, GpuFormat.RGBA8_SNORM);
        int[] offsets = {0,12,16,24,28,32,36,44,48};
        for (int i = 0; i < names.size(); i++) {
            var element = format.getElements().get(i);
            if (!element.name().equals(names.get(i)) || element.format() != types.get(i) || element.offset() != offsets[i]) return false;
        }
        return true;
    }

    RenderType activeLayer() throws IllegalAccessException {
        return extended.getBoolean(null) && blockEntities.getBoolean(null) ? blockEntityLayer : null;
    }

    boolean matches(VertexFormat format) { return terrain == format; }
}
