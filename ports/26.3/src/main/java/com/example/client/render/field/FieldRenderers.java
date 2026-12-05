package com.example.client.render.field;

import com.example.block.LineArrayPose;
import com.example.block.LineArraySpeakerBlock;
import com.example.block.ModBlocks;
import com.example.util.LoadedWorldAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderers;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.util.WeakHashMap;
import java.util.function.Consumer;

public final class FieldRenderers {
    private FieldRenderers() {}

    public static void register() {
        FieldWorldGeometry.register();
        IrisCabinetRenderer.register();
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> IrisCabinetRenderer.release());
        // Fabric's disconnect event can run on Netty. Its level-change event skips a null level.
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (client.level == null) IrisCabinetRenderer.release();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> IrisCabinetRenderer.release());
        FieldInstallations.register();
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                Identifier.fromNamespaceAndPath("miningqwq", "field_meshes"), FieldMesh.INSTANCE);
        SpecialModelRenderers.ID_MAPPER.put(Identifier.fromNamespaceAndPath("miningqwq", "field"), ItemDefinition.CODEC);
        BlockEntityRendererRegistry.register(ModBlocks.SPEAKER_BLOCK_ENTITY, context -> new Equipment<>());
        BlockEntityRendererRegistry.register(ModBlocks.MUSIC_CONSOLE_BLOCK_ENTITY, context -> new Equipment<>());
    }

    record Lighting(float[] diffuse, float illumination, float direct) {
        static Lighting sample(Level world, BlockPos pos, Direction front, int light) {
            var left = front.getCounterClockWise();
            var shade = world.dimensionType().cardinalLightType().get();
            double angle = Math.toRadians(world.environmentAttributes().getValue(EnvironmentAttributes.SUN_ANGLE, pos));
            float east = (float) -Math.sin(angle), up = (float) Math.cos(angle);
            float sun = world.dimensionType().hasSkyLight() ? Math.clamp(up*5f, 0f, 1f)*(1-world.getRainLevel(1f)) : 0f;
            int sky = LightCoordsUtil.sky(light);
            int level = Math.max(LightCoordsUtil.block(light), sky - world.getSkyDarken());
            float illumination = .06f + .94f * Lightmap.getBrightness(world.dimensionType(), level);
            return new Lighting(new float[]{shade.byFace(front), shade.byFace(front.getOpposite()),
                    shade.byFace(left), shade.byFace(left.getOpposite()), shade.down(), shade.up(),
                    -left.getStepX()*east, up, -front.getStepX()*east}, illumination, sun*sky/15f);
        }
    }

    private static final class State extends BlockEntityRenderState {
        String mesh;
        Direction facing;
        Matrix4f arrayTransform;
        Lighting lighting;
    }

    private static final class Equipment<T extends BlockEntity> implements BlockEntityRenderer<T, State> {
        private final WeakHashMap<BlockEntity, CabinetDetail> detailLevels = new WeakHashMap<>();

        @Override public State createRenderState() { return new State(); }

        @Override public void extractRenderState(T entity, State render, float tick, Vec3 eye, ModelFeatureRenderer.CrumblingOverlay crumbling) {
            BlockEntityRenderer.super.extractRenderState(entity, render, tick, eye, crumbling);
            render.mesh = null;
            var block = entity.getBlockState();
            var pos = entity.getBlockPos();
            var world = entity.getLevel();
            if (world == null || entity.isRemoved() || LoadedWorldAccess.getBlockEntity(world, pos) != entity) return;
            boolean array = block.getBlock() instanceof LineArraySpeakerBlock;
            var client = Minecraft.getInstance();
            var camera = client.gameRenderer.mainCamera();
            var frustum = camera.getCullFrustum();
            if (frustum != null && !frustum.isVisible(new AABB(pos).inflate(array ? 3 : 1))) return;
            render.facing = block.getValue(BlockStateProperties.HORIZONTAL_FACING);
            render.arrayTransform = array ? LineArrayPose.deltaMatrix(block.getValue(LineArraySpeakerBlock.LAYER),
                    LineArraySpeakerBlock.CURVE_START_LAYER, LineArraySpeakerBlock.TILT_STEP_DEG, render.facing) : null;
            String mesh = "block/" + BuiltInRegistries.BLOCK.getKey(block.getBlock()).getPath();
            if (!block.is(ModBlocks.MUSIC_CONSOLE_BLOCK)) {
                var center = new Vector3f(.5f);
                if (array) render.arrayTransform.transformPosition(center);
                var forward = camera.forwardVector();
                double depth = (pos.getX()-eye.x+center.x)*forward.x() + (pos.getY()-eye.y+center.y)*forward.y()
                        + (pos.getZ()-eye.z+center.z)*forward.z();
                double focalPixels = .5 * client.gameRenderer.mainRenderTarget().height / Math.tan(Math.toRadians(camera.getFov()) * .5);
                var previous = detailLevels.get(entity);
                var detail = CabinetDetail.select(focalPixels, Math.abs(depth), previous);
                if (detail != previous) detailLevels.put(entity, detail);
                mesh = detail.prefix + mesh;
            }
            render.mesh = mesh;
            render.lighting = Lighting.sample(world, pos, render.facing, render.lightCoords);
        }

        @Override public void submit(State state, PoseStack matrices, SubmitNodeCollector collector, CameraRenderState camera) {
            if (state.mesh == null) return;
            matrices.pushPose();
            if (state.arrayTransform != null) matrices.mulPose(state.arrayTransform);
            face(matrices, state.facing);
            var light = state.lighting;
            FieldMesh.INSTANCE.submit(state.mesh, matrices, collector, light.diffuse, light.illumination, light.direct, camera);
            matrices.popPose();
        }

        @Override public int getViewDistance() { return Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + 4; }
        @Override public boolean shouldRenderOffScreen() { return true; }
    }

    static void face(PoseStack matrices, Direction front) {
        matrices.translate(.5f, 0, .5f);
        matrices.rotateDegrees(Axis.YP, 180 - front.toYRot());
        matrices.translate(-.5f, 0, -.5f);
    }

    private record ItemDefinition(String mesh) implements SpecialModelRenderer.Unbaked<ItemLight> {
        static final MapCodec<ItemDefinition> CODEC = Codec.STRING.fieldOf("mesh").xmap(ItemDefinition::new, ItemDefinition::mesh);
        @Override public MapCodec<ItemDefinition> type() { return CODEC; }
        @Override public SpecialModelRenderer<ItemLight> bake(SpecialModelRenderer.BakingContext context) { return new ItemSurface(mesh); }
    }

    private record ItemLight(DimensionType dimension, int skyDarken) {
        float illumination(int packedLight) {
            int level = Math.max(LightCoordsUtil.block(packedLight), LightCoordsUtil.sky(packedLight) - skyDarken);
            float fraction = level / 15f;
            float brightness = dimension == null ? fraction / (4 - 3 * fraction) : Lightmap.getBrightness(dimension, level);
            return .06f + .94f * brightness;
        }
    }

    private record ItemSurface(String mesh) implements SpecialModelRenderer<ItemLight> {
        private static final float[] ITEM_LIGHT = {.92f,.78f,.73f,.86f,.53f,1f,.37f,.76f,-.53f};
        @Override public ItemLight extractArgument(ItemStack stack) {
            var world = Minecraft.getInstance().level;
            return world == null ? new ItemLight(null, 0) : new ItemLight(world.dimensionType(), world.getSkyDarken());
        }
        @Override public void getExtents(Consumer<Vector3fc> output) { FieldMesh.INSTANCE.extents(mesh, output); }
        @Override public void submit(ItemLight data, PoseStack matrices, SubmitNodeCollector collector, int light, int overlay,
                                     boolean glint, int outline) {
            FieldMesh.INSTANCE.submit(mesh, matrices, collector, ITEM_LIGHT, data.illumination(light), 1f, null);
        }
    }
}
