package com.example.client.render;

import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Direction;

/**
 * Registers {@link LineArrayBakedModel} for the tilted ({@code layer>0}) variants of the
 * line-array speaker. The pose is derived from the blockstate {@code LAYER} property at
 * chunk-mesh-build time, so the pose matrix is applied once per block into the chunk mesh.
 *
 * <p>Layer-0 (top) cabinets keep the vanilla blockstate model — they are upright and render
 * through the fastest vanilla path with full AO.
 */
public final class LineArrayModelPlugin implements ModelLoadingPlugin {
    /** The line-array speaker block's registry id (used as the ModelIdentifier id part). */
    private static final Identifier LINE_ARRAY_BLOCK = Identifier.of("miningqwq", "line_array_speaker");

    @Override
    public void initialize(ModelLoadingPlugin.Context context) {
        context.modifyBlockModelAfterBake().register((model, ctx) -> {
            if (ctx.id() == null || !ctx.id().id().equals(LINE_ARRAY_BLOCK)) {
                return model;
            }
            String variant = ctx.id().variant();
            int layer = parseLayer(variant);
            if (layer <= 0) {
                return model; // upright top module: vanilla path
            }
            if (parseFacing(variant) == null) {
                return model; // malformed variant: keep vanilla
            }
            return new LineArrayBakedModel(model);
        });
    }

    /** Convenience hook: register the plugin from the client initializer. */
    public static void register() {
        ModelLoadingPlugin.register(new LineArrayModelPlugin());
    }

    /** Parse {@code facing=xxx} from a variant string like {@code facing=west,layer=3}. */
    private static Direction parseFacing(String variant) {
        for (String part : variant.split(",")) {
            if (part.startsWith("facing=")) {
                Direction dir = Direction.byName(part.substring("facing=".length()));
                if (dir != null && dir.getAxis() != Direction.Axis.Y) {
                    return dir;
                }
            }
        }
        return null;
    }

    /** Parse {@code layer=xxx} from a variant string; returns 0 if absent. */
    private static int parseLayer(String variant) {
        for (String part : variant.split(",")) {
            if (part.startsWith("layer=")) {
                try {
                    return Integer.parseInt(part.substring("layer=".length()));
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }
}
