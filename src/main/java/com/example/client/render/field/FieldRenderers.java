package com.example.client.render.field;

import com.example.block.ModBlocks;
import com.example.util.LoadedWorldAccess;
import com.example.block.LineArrayPose;
import com.example.block.LineArraySpeakerBlock;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Frustum;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.util.math.Box;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.world.World;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.client.render.entity.model.LoadedEntityModels;
import net.minecraft.client.render.item.model.special.SpecialModelRenderer;
import net.minecraft.client.render.item.model.special.SpecialModelTypes;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ModelTransformationMode;
import net.minecraft.registry.Registries;
import net.minecraft.resource.ResourceType;
import net.minecraft.state.property.Properties;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;

public final class FieldRenderers {
    private static Frustum frustum;
    private static double focalPixels;
    private FieldRenderers() {}

    static double focalPixels() { return focalPixels; }

    public static void releaseWorldBuffers() {
        FieldInstallations.release();
        FieldMesh.INSTANCE.releaseWorldBuffers();
    }

    public static void register() {
        FieldInstallations.register();
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(
                client -> releaseWorldBuffers());
        WorldRenderEvents.START.register(context -> {
            FieldMesh.INSTANCE.beginFrame();
            var projection = context.projectionMatrix();
            focalPixels = projection.m23() == -1f
                    ? .5 * MinecraftClient.getInstance().getFramebuffer().textureHeight * projection.m11() : 0;
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(context -> frustum = context.frustum());
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(FieldMesh.INSTANCE);
        SpecialModelTypes.ID_MAPPER.put(Identifier.of("miningqwq","field"), ItemDefinition.CODEC);
        BlockEntityRendererRegistry.register(ModBlocks.SPEAKER_BLOCK_ENTITY, context -> new Equipment<>());
        BlockEntityRendererRegistry.register(ModBlocks.MUSIC_CONSOLE_BLOCK_ENTITY, context -> new Equipment<>());
        BlockEntityRendererRegistry.register(ModBlocks.MIC_UNIT_ENTITY, context -> new Equipment<>());
    }

    static final class Equipment<T extends BlockEntity> implements BlockEntityRenderer<T> {
        private final java.util.WeakHashMap<BlockEntity, CabinetDetail> detailLevels = new java.util.WeakHashMap<>();

        @Override
        public void render(T entity, float delta, MatrixStack matrices, VertexConsumerProvider buffers,
                           int light, int overlay) {
            var state = entity.getCachedState();
            var world = entity.getWorld();
            // The no-cull set survives until the render section is rebuilt after removal.
            if (world == null || entity.isRemoved() || LoadedWorldAccess.getBlockEntity(world,entity.getPos()) != entity) return;
            // Models extend beyond the occupied block. Include the curved array displacement.
            var bounds = new Box(entity.getPos()).expand(state.getBlock() instanceof LineArraySpeakerBlock ? 3 : 1);
            if (!WireCoverage.SHADER_PACK.getAsBoolean() && frustum != null && !frustum.isVisible(bounds)) return;
            String model = "block/" + Registries.BLOCK.getId(state.getBlock()).getPath();
            Direction front = state.get(Properties.HORIZONTAL_FACING);
            matrices.push();
            float cx = .5f, cy = .5f, cz = .5f;
            if (state.getBlock() instanceof LineArraySpeakerBlock) {
                var pose = LineArrayPose.deltaMatrix(state.get(LineArraySpeakerBlock.LAYER),
                        LineArraySpeakerBlock.CURVE_START_LAYER, LineArraySpeakerBlock.TILT_STEP_DEG, front);
                matrices.multiplyPositionMatrix(pose);
                var center = pose.transformPosition(cx, cy, cz, new org.joml.Vector3f());
                cx = center.x; cy = center.y; cz = center.z;
            }
            if (!state.isOf(ModBlocks.MUSIC_CONSOLE_BLOCK)) {
                var camera = MinecraftClient.getInstance().gameRenderer.getCamera();
                var forward = camera.getHorizontalPlane();
                var eye = camera.getPos();
                var p = entity.getPos();
                double depth = (p.getX() - eye.x + cx) * forward.x
                        + (p.getY() - eye.y + cy) * forward.y + (p.getZ() - eye.z + cz) * forward.z;
                CabinetDetail previous = detailLevels.get(entity);
                CabinetDetail level = CabinetDetail.select(focalPixels, Math.abs(depth), previous);
                if (previous != level) detailLevels.put(entity, level);
                model = level.prefix + model;
            }
            face(matrices,front);
            float[] diffuse = diffuse(world,front);
            if (FieldMesh.INSTANCE.hasControls(model))
                FieldMesh.INSTANCE.drawControls(model, MicHardware.sample(entity), matrices, buffers, light, diffuse, front.ordinal());
            else FieldMesh.INSTANCE.draw(model,matrices,buffers,light,diffuse,front.ordinal());
            matrices.pop();
        }

        @Override
        public int getRenderDistance() {
            return MinecraftClient.getInstance().options.getClampedViewDistance() * 16 + 4;
        }

        @Override
        public boolean rendersOutsideBoundingBox(T entity) { return true; }
    }

    static void face(MatrixStack matrices, Direction front) {
        matrices.translate(.5f,0,.5f);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(180-front.getPositiveHorizontalDegrees()));
        matrices.translate(-.5f,0,-.5f);
    }

    static float[] diffuse(World world, Direction front) {
        var left = front.rotateYCounterclockwise();
        // Minecraft's sun travels east to west. Express the actual sky direction in model space.
        double angle=world.getSkyAngle(1f)*Math.PI*2;
        float east=(float)-Math.sin(angle), up=(float)Math.cos(angle);
        float sun=world.getDimension().hasSkyLight() ? Math.clamp(up*5f,0f,1f)*(1-world.getRainGradient(1f)) : 0f;
        return new float[]{world.getBrightness(front,true),world.getBrightness(front.getOpposite(),true),
                world.getBrightness(left,true),world.getBrightness(left.getOpposite(),true),
                world.getBrightness(Direction.DOWN,true),world.getBrightness(Direction.UP,true),
                -left.getOffsetX()*east,up,-front.getOffsetX()*east,sun};
    }

    private record ItemDefinition(String mesh) implements SpecialModelRenderer.Unbaked {
        static final MapCodec<ItemDefinition> CODEC = Codec.STRING.fieldOf("mesh")
                .xmap(ItemDefinition::new, ItemDefinition::mesh);
        @Override public MapCodec<ItemDefinition> getCodec() { return CODEC; }
        @Override public SpecialModelRenderer<?> bake(LoadedEntityModels models) { return new ItemSurface(mesh); }
    }

    private record ItemSurface(String mesh) implements SpecialModelRenderer<Void> {
        private static final float[] ITEM_LIGHT = {.92f,.78f,.73f,.86f,.53f,1f,.37f,.76f,-.53f};
        @Override public Void getData(ItemStack stack) { return null; }
        @Override public void render(Void data, ModelTransformationMode mode, MatrixStack matrices,
                                     VertexConsumerProvider buffers, int light, int overlay, boolean glint) {
            FieldMesh.INSTANCE.drawItem(mesh,matrices,buffers,light,ITEM_LIGHT,mode.isFirstPerson());
        }
    }
}
