package com.example.client.render.field;

import com.google.gson.JsonArray;
import com.mojang.blaze3d.systems.RenderSystem;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.resource.ResourceManager;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FieldMesh implements SimpleSynchronousResourceReloadListener {
    static final FieldMesh INSTANCE = new FieldMesh();
    private long frame;
    private record Mesh(List<Quad> solid, List<Quad> wires, CabinetSurface cabinet, float[] wireBounds) {}

    private static float[] wireBounds(List<Quad> wires) {
        if (wires.isEmpty()) return new float[0];
        var min = new Vector3f(Float.POSITIVE_INFINITY);
        var max = new Vector3f(Float.NEGATIVE_INFINITY);
        for (Quad quad : wires) {
            float[] v = quad.vertices;
            for (int j = 0; j < v.length; j += 3) {
                min.x = Math.min(min.x, v[j]);     max.x = Math.max(max.x, v[j]);
                min.y = Math.min(min.y, v[j + 1]); max.y = Math.max(max.y, v[j + 1]);
                min.z = Math.min(min.z, v[j + 2]); max.z = Math.max(max.z, v[j + 2]);
            }
        }
        float[] corners = new float[24];
        for (int i = 0; i < 8; i++) {
            corners[3 * i] = (i & 1) == 0 ? min.x : max.x;
            corners[3 * i + 1] = (i & 2) == 0 ? min.y : max.y;
            corners[3 * i + 2] = (i & 4) == 0 ? min.z : max.z;
        }
        return corners;
    }

    /** World cabinets share geometry even when they use different lightmap values or orientations. */
    private static final class CabinetSurface {
        private record Paint(int rgb, Side side, FaceLight normal) {
            int lit(float[] scene, float sun, float brightness) {
                float shade = normal == null ? scene[side.ordinal()] : normal.lit(scene, sun);
                return color(rgb, shade * brightness) | 0xff000000;
            }
        }

        private static final class Lighting {
            final int[] colors;
            final float[] scene = new float[10];
            float sun, brightness;
            VertexBuffer buffer;
            long lastFrame;

            Lighting(int paints) {
                colors = new int[paints];
            }
        }

        private final List<Quad> faces;
        private final Paint[] paints;
        private final int[] facePaint;
        private final int[] packedColors;
        // Bound the native GPU footprint even if a resource pack has many light variants.
        private final LinkedHashMap<Integer, Lighting> variants = new LinkedHashMap<>(8, 0.75f, true);

        CabinetSurface(List<Quad> faces) {
            this.faces = faces;
            var palette = new LinkedHashMap<Paint, Integer>();
            facePaint = new int[faces.size()];
            for (int i = 0; i < faces.size(); i++) {
                Quad face = faces.get(i);
                var paint = new Paint(face.rgb, face.light == null ? face.side : null, face.light);
                facePaint[i] = palette.computeIfAbsent(paint, key -> palette.size());
            }
            paints = palette.keySet().toArray(Paint[]::new);
            packedColors = new int[paints.length];
        }

        boolean draw(Matrix4f pose, int key, float[] scene, float sun, float brightness, long frame) {
            Lighting lighting = variants.get(key);
            if (lighting == null) {
                if (variants.size() == 6) {
                    if (variants.firstEntry().getValue().lastFrame == frame) return false;
                    variants.pollFirstEntry().getValue().buffer.close();
                }
                lighting = new Lighting(paints.length);
            }
            lighting.lastFrame = frame;
            if (lighting.buffer == null || lighting.sun != sun || lighting.brightness != brightness
                    || !Arrays.equals(lighting.scene, scene)) {
                boolean changed = lighting.buffer == null;
                for (int i = 0; i < paints.length; i++) {
                    int rgb = paints[i].lit(scene, sun, brightness);
                    changed |= lighting.colors[i] != rgb;
                    lighting.colors[i] = rgb;
                }
                System.arraycopy(scene, 0, lighting.scene, 0, scene.length);
                lighting.sun = sun;
                lighting.brightness = brightness;
                if (changed) {
                    final int[] colors = lighting.colors;
                    var replacement = VertexBuffer.createAndUpload(VertexFormat.DrawMode.QUADS,
                            VertexFormats.POSITION_COLOR, out -> {
                                for (int i = 0; i < faces.size(); i++) {
                                    float[] v = faces.get(i).vertices;
                                    for (int j = 0; j < 12; j += 3)
                                        out.vertex(v[j], v[j+1], v[j+2]).color(colors[facePaint[i]]);
                                }
                            });
                    if (lighting.buffer != null) lighting.buffer.close();
                    lighting.buffer = replacement;
                }
            }
            if (lighting.buffer == null) return false;
            variants.put(key, lighting);
            Surface.INSTANCE.startDrawing();
            try {
                lighting.buffer.bind();
                lighting.buffer.draw(new Matrix4f(RenderSystem.getModelViewMatrix()).mul(pose),
                        RenderSystem.getProjectionMatrix(), RenderSystem.getShader());
            } finally {
                VertexBuffer.unbind();
                Surface.INSTANCE.endDrawing();
            }
            return true;
        }

        boolean submit(Matrix4f pose, VertexConsumer out, float[] scene, float sun, float brightness) {
            Object writer = SodiumCabinetBatch.writer(out);
            if (writer == null) return false;
            for (int i = 0; i < paints.length; i++) {
                int argb = paints[i].lit(scene, sun, brightness);
                packedColors[i] = Integer.reverseBytes((argb << 8) | 255);
            }
            // Chunk the stream to bound stack use even for resource-pack replacement meshes.
            final int batchQuads = 128;
            var position = new Vector3f();
            try (var stack = MemoryStack.stackPush()) {
                long base = stack.nmalloc(16, batchQuads * 4 * 16);
                for (int first = 0; first < faces.size(); first += batchQuads) {
                    int end = Math.min(faces.size(), first + batchQuads);
                    long dst = base;
                    for (int i = first; i < end; i++) {
                        float[] vertices = faces.get(i).vertices;
                        int color = packedColors[facePaint[i]];
                        for (int j = 0; j < 12; j += 3) {
                            pose.transformPosition(vertices[j], vertices[j + 1], vertices[j + 2], position);
                            MemoryUtil.memPutFloat(dst, position.x);
                            MemoryUtil.memPutFloat(dst + 4, position.y);
                            MemoryUtil.memPutFloat(dst + 8, position.z);
                            MemoryUtil.memPutInt(dst + 12, color);
                            dst += 16;
                        }
                    }
                    try (var scratch = MemoryStack.stackPush()) {
                        SodiumCabinetBatch.push(writer, scratch, base, (end - first) * 4);
                    }
                }
            }
            return true;
        }

        void close() {
            for (Lighting variant : variants.values()) if (variant.buffer != null) variant.buffer.close();
            variants.clear();
        }
    }
    private Map<String, Mesh> meshes = Map.of();
    private Map<String, MicHardware<Quad>> controls = Map.of();
    private Quad transmitter;

    boolean hasControls(String id) { return controls.containsKey(id); }

    /** Raise the emissive copy fractionally above the unlit glass, once at reload. */
    private static Quad indicator(Quad face) {
        float[] v = face.vertices.clone();
        float y = face.light == null ? 0 : face.light.ny;
        float z = face.light == null ? -1 : face.light.nz;
        for (int i=0; i<12; i+=3) {
            v[i+1] += y * .00084f;
            v[i+2] += z * .00084f;
        }
        return new Quad(v, face.rgb, face.side, face.light);
    }


    void beginFrame() {
        frame++;
    }

    // Position and RGB are the only vertex attributes. This shader has no samplers.
    private static final class Surface extends RenderLayer {
        static final Surface INSTANCE = new Surface();
        private Surface() {
            super("mq_field", VertexFormats.POSITION_COLOR, VertexFormat.DrawMode.QUADS,
                    262144, false, false, () -> {
                        POSITION_COLOR_PROGRAM.startDrawing();
                        LEQUAL_DEPTH_TEST.startDrawing();
                        ENABLE_CULLING.startDrawing();
                        NO_TRANSPARENCY.startDrawing();
                        ALL_MASK.startDrawing();
                    }, () -> {
                        ALL_MASK.endDrawing();
                        NO_TRANSPARENCY.endDrawing();
                        ENABLE_CULLING.endDrawing();
                        LEQUAL_DEPTH_TEST.endDrawing();
                        POSITION_COLOR_PROGRAM.endDrawing();
                    });
        }
    }

    private enum Side {
        NORTH(0,2,3,1), SOUTH(4,5,7,6), WEST(0,4,6,2),
        EAST(1,3,7,5), DOWN(0,1,5,4), UP(2,6,7,3);
        final int[] corners;
        Side(int... corners) { this.corners = corners; }
    }

    private record Quad(float[] vertices, int rgb, Side side, FaceLight light) {}

    /** Face normals come from the authored cuboid axes, independent of its pigment. */
    private record FaceLight(int x, int y, int z, float wx, float wy, float wz, float nx, float ny, float nz) {
        static FaceLight from(Vector3f normal) {
            return new FaceLight((normal.x < 0 ? Side.WEST : Side.EAST).ordinal(),
                    (normal.y < 0 ? Side.DOWN : Side.UP).ordinal(),
                    (normal.z < 0 ? Side.NORTH : Side.SOUTH).ordinal(),
                    normal.x * normal.x, normal.y * normal.y, normal.z * normal.z, normal.x, normal.y, normal.z);
        }
        float lit(float[] scene,float sun) {
            float diffuse = sample(scene);
            float incidence = Math.max(0f, nx*scene[6]+ny*scene[7]+nz*scene[8]);
            return Math.min(1.28f, diffuse*(1-.27f*sun)+.68f*sun*incidence);
        }
        float sample(float[] scene) { return wx * scene[x] + wy * scene[y] + wz * scene[z]; }
    }

    private record Frame(Vector3f at, Vector3f x, Vector3f y, Vector3f z) {
        static Vector3f vector(JsonElement data) {
            var v = data.getAsJsonArray();
            return new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
        }
        static Frame read(JsonArray data) {
            var x = vector(data.get(1));
            var y = vector(data.get(2));
            return new Frame(vector(data.get(0)).div(16), x, y, x.cross(y, new Vector3f()));
        }
        Vector3f normal(Side side) {
            return switch (side) {
                case EAST -> x;
                case WEST -> new Vector3f(x).negate();
                case UP -> y;
                case DOWN -> new Vector3f(y).negate();
                case SOUTH -> z;
                case NORTH -> new Vector3f(z).negate();
            };
        }
        void transform(float[] vertices) {
            for (int i = 0; i < vertices.length; i += 3) {
                float u = vertices[i], v = vertices[i+1], w = vertices[i+2];
                vertices[i]   = at.x + u*x.x + v*y.x + w*z.x;
                vertices[i+1] = at.y + u*x.y + v*y.y + w*z.y;
                vertices[i+2] = at.z + u*x.z + v*y.z + w*z.z;
            }
        }
    }

    @Override
    public Identifier getFabricId() {
        return Identifier.of("miningqwq", "field_meshes");
    }

    @Override
    public void reload(ResourceManager manager) {
        Map<String, Mesh> loaded = new HashMap<>();
        Map<String, CabinetDriverParts> driverParts = new HashMap<>();
        Map<String, MicHardware.Parts<Quad>> panels = new HashMap<>();
        Map<String, MicHardware<Quad>> hardware = new HashMap<>();
        List<Quad> lenses = new ArrayList<>(1);
        var resources = manager.findResources("field_meshes",
                id -> id.getNamespace().equals("miningqwq") && id.getPath().endsWith(".json"));
        resources.forEach((id, resource) -> {
            List<Quad> solid = new ArrayList<>(), wires = new ArrayList<>();
            int headStart=-1;
            var parts = new CabinetDriverParts();
            String path = id.getPath();
            String name = path.substring("field_meshes/".length(), path.length()-5);
            var panel = MicHardware.panel(name) && manager.getAllResources(id).size()==1 ? new MicHardware.Parts<Quad>() : null;
            if (panel != null) panels.put(name, panel);
            boolean handset = name.equals("block/stage_microphone") && manager.getAllResources(id).size()==1;
            try (Reader reader = resource.getReader()) {
                for (JsonElement entry : JsonParser.parseReader(reader).getAsJsonArray()) {
                    JsonObject box = entry.getAsJsonObject();
                    String partName = box.get("name").getAsString();
                    if (partName.equals("recessed baffle") && headStart<0) headStart=solid.size();
                    var faces = partName.startsWith("cloth ") ? wires : solid;
                    if (faces == solid) parts.mark(partName, solid.size());
                    if (panel != null) panel.box(partName);
                    JsonArray lo = box.getAsJsonArray("from");
                    JsonArray hi = box.getAsJsonArray("to");
                    int color = Integer.parseInt(box.get("rgb").getAsString(),16);
                    Frame frame = box.has("frame") ? Frame.read(box.getAsJsonArray("frame")) : null;
                    for (JsonElement direction : box.getAsJsonArray("faces")) {
                        Side side = Side.valueOf(direction.getAsString().toUpperCase(java.util.Locale.ROOT));
                        float[] vertices = new float[12];
                        int index = 0;
                        for (int corner : side.corners) {
                            for (int axis = 0; axis < 3; axis++) {
                                vertices[index++] = ((corner & (1 << axis)) == 0 ? lo : hi)
                                        .get(axis).getAsFloat() / 16f;
                            }
                        }
                        if (box.has("rotation")) {
                            JsonObject rotation = box.getAsJsonObject("rotation");
                            var origin = rotation.getAsJsonArray("origin");
                            Vector3f pivot = new Vector3f(origin.get(0).getAsFloat()/16,
                                    origin.get(1).getAsFloat()/16,origin.get(2).getAsFloat()/16);
                            float angle = (float)Math.toRadians(rotation.get("angle").getAsFloat());
                            for (int i=0;i<12;i+=3) {
                                var point = new Vector3f(vertices[i],vertices[i+1],vertices[i+2]).sub(pivot);
                                switch (rotation.get("axis").getAsString()) {
                                    case "x" -> point.rotateX(angle);
                                    case "y" -> point.rotateY(angle);
                                    case "z" -> point.rotateZ(angle);
                                    default -> throw new IllegalArgumentException("Unknown tube axis");
                                }
                                point.add(pivot);
                                vertices[i]=point.x; vertices[i+1]=point.y; vertices[i+2]=point.z;
                            }
                        }
                        FaceLight faceLight = null;
                        if (frame != null) {
                            frame.transform(vertices);
                            faceLight = FaceLight.from(frame.normal(side));
                        }
                        var quad = new Quad(vertices, color, side, faceLight);
                        if (panel != null) panel.face(quad, side==Side.NORTH);
                        if (handset && "transmit lens".equals(partName) && side==Side.NORTH) lenses.add(indicator(quad));
                        faces.add(quad);
                    }
                }
            } catch (IOException | RuntimeException e) {
                throw new IllegalArgumentException("Invalid MQ / FIELD mesh " + id, e);
            }
            if (headStart>0 && name.endsWith("/stage_lamp")) {
                List<Quad> bracket=List.copyOf(solid.subList(0,headStart));
                loaded.put("mount/"+name, new Mesh(bracket,List.of(),new CabinetSurface(bracket),wireBounds(List.of())));
                solid=solid.subList(headStart,solid.size());
            }
            List<Quad> faces = List.copyOf(solid);
            boolean detailed = CabinetDetail.hasDetailLevels(name);
            if (detailed && manager.getAllResources(id).size() == 1) driverParts.put(name, parts);
            loaded.put(name, new Mesh(faces, List.copyOf(wires),
                    (detailed || name.endsWith("/stage_lamp")) && !faces.isEmpty() ? new CabinetSurface(faces) : null, wireBounds(wires)));
        });
        // Retain fine grilles, hardware and lettering while reducing the smallest curved facets.
        // Explicit replacement packs retain ownership of their authored geometry.
        for (var entry : driverParts.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("block/") || loaded.containsKey("mid/" + name)
                    || !driverParts.containsKey("far/" + name)) continue;
            Mesh fine = loaded.get(name), far = loaded.get("far/" + name);
            var faces = entry.getValue().intermediate(fine.solid, driverParts.get("far/" + name), far.solid);
            if (!faces.isEmpty()) loaded.put("mid/" + name,
                    new Mesh(faces, fine.wires, new CabinetSurface(faces), fine.wireBounds));
        }
        for (Mesh mesh : meshes.values()) if (mesh.cabinet != null) mesh.cabinet.close();
        for (var panel : panels.entrySet()) {
            for (var prefix : List.of("", "mid/")) {
                String id = prefix + panel.getKey();
                Mesh model = loaded.get(id);
                if (model == null) continue;
                var layout = panel.getValue().assemble(id, model.solid, (key, quads) ->
                        loaded.put(key, new Mesh(quads, List.of(), new CabinetSurface(quads), wireBounds(List.of()))), FieldMesh::indicator);
                if (layout != null) hardware.put(id, layout);
            }
        }
        transmitter = lenses.size()==1 ? lenses.getFirst() : null;
        controls = Map.copyOf(hardware);
        meshes = Map.copyOf(loaded);
    }

    void releaseWorldBuffers() {
        for (Mesh mesh : meshes.values()) if (mesh.cabinet != null) mesh.cabinet.close();
    }

    // Reflectance is independent of geometry. Diffuse light is calculated at draw time.
    void draw(String id, MatrixStack matrices, VertexConsumerProvider buffers, int light, float[] diffuse) {
        draw(id, matrices, buffers, light, diffuse, -1);
    }

    void draw(String id, MatrixStack matrices, VertexConsumerProvider buffers, int light, float[] diffuse,
              int facing) {
        draw(id, matrices, buffers, light, diffuse, facing, false);
    }

    void drawItem(String id, MatrixStack matrices, VertexConsumerProvider buffers, int light, float[] diffuse,
                  boolean firstPerson) {
        draw(id,matrices,buffers,light,diffuse);
        if (firstPerson && transmitter!=null && id.equals("block/stage_microphone") &&
                com.example.stagelink.MicClient.transmitting())
            emit(transmitter, matrices.peek().getPositionMatrix(), buffers.getBuffer(Surface.INSTANCE), 0x58ff9f);
    }

    void drawControls(String id, com.example.stagelink.MicMeter state, MatrixStack matrices,
                      VertexConsumerProvider buffers, int light, float[] diffuse, int facing) {
        var panel = controls.get(id);
        if (panel == null) {
            draw(id, matrices, buffers, light, diffuse, facing);
            return;
        }
        panel.draw(state, (key, y, z) -> {
            matrices.push();
            matrices.translate(0f, y, z);
            draw(key, matrices, buffers, light, diffuse, facing);
            matrices.pop();
        });
        if (panel.illuminated(state)) {
            var pose = matrices.peek().getPositionMatrix();
            var out = buffers.getBuffer(Surface.INSTANCE);
            panel.lights(state, (q, rgb) -> emit(q, pose, out, rgb));
        }
    }

    void drawAfterPack(String id, MatrixStack matrices, VertexConsumerProvider.Immediate buffers,
                       int light, float[] diffuse, int facing) {
        draw(id, matrices, buffers, light, diffuse, facing, true);
    }

    private void draw(String id, MatrixStack matrices, VertexConsumerProvider buffers, int light, float[] diffuse,
                      int facing, boolean afterPack) {
        Mesh mesh = meshes.get(id);
        if (mesh == null && id.startsWith("mid/")) mesh = meshes.get(id.substring(4));
        if (mesh == null && id.startsWith("far/")) mesh = meshes.get(id.substring(4));
        if (mesh == null) return;
        Matrix4f pose = matrices.peek().getPositionMatrix();
        var world = MinecraftClient.getInstance().world;
        int block = LightmapTextureManager.getBlockLightCoordinates(light);
        int sky = LightmapTextureManager.getSkyLightCoordinates(light);
        int level = Math.max(block, sky - (world == null ? 0 : world.getAmbientDarkness()));
        float ambient = world == null ? 0f : world.getDimension().ambientLight();
        float illumination = .06f + .94f * LightmapTextureManager.getBrightness(ambient,level);
        float direct = diffuse.length>9 ? diffuse[9]*sky/15f : 1f;
        boolean worldCabinet = mesh.cabinet != null && facing >= 0;
        boolean packedPass = !afterPack && (worldCabinet || !mesh.wires.isEmpty()) && WireCoverage.SHADER_PACK.getAsBoolean();
        boolean submitted = false;
        if (worldCabinet) {
            if (!packedPass && (afterPack || buffers.getClass() == VertexConsumerProvider.Immediate.class)) {
                submitted = mesh.cabinet.draw(pose, (facing << 8) | (sky << 4) | block,
                        diffuse, direct, illumination, frame);
            }
            if (submitted && mesh.wires.isEmpty()) return;
        }
        VertexConsumer out = buffers.getBuffer(Surface.INSTANCE);
        if (worldCabinet && !submitted) submitted = mesh.cabinet.submit(pose, out, diffuse, direct, illumination);
        if (!submitted) for (Quad quad : mesh.solid) {
            float shade = quad.light == null ? diffuse[quad.side.ordinal()] : quad.light.lit(diffuse,direct);
            emit(quad,pose,out,color(quad.rgb,shade*illumination));
        }
        if (mesh.wires.isEmpty()) return;
        WireCoverage filter = packedPass ? null : new WireCoverage(pose);
        // If the wire crosses the camera's near plane, let the hardware clip its true cuboids.
        boolean useCoverage = filter != null;
        if (useCoverage && !filter.inFront(mesh.wireBounds, .001f)) for (Quad quad : mesh.wires) {
            if (!filter.inFront(quad.vertices, .0001f)) { useCoverage=false; break; }
        }
        if (useCoverage) out=buffers.getBuffer(WireCoverage.LAYER);
        for (Quad quad : mesh.wires) {
            int rgb=color(quad.rgb,(quad.light == null ? diffuse[quad.side.ordinal()] : quad.light.sample(diffuse))*illumination);
            if (useCoverage) {
                filter.draw(quad.vertices,quad.side==Side.SOUTH || quad.side==Side.DOWN,rgb,out);
            } else emit(quad,pose,out,rgb);
        }
    }

    private static int color(int rgb, float shade) {
        return Math.min(255,Math.round((rgb >> 16)*shade))<<16
                | Math.min(255,Math.round((rgb >> 8 & 255)*shade))<<8
                | Math.min(255,Math.round((rgb & 255)*shade));
    }

    private static void emit(Quad quad, Matrix4f pose, VertexConsumer out, int rgb) {
        for (int i=0;i<12;i+=3) {
            out.vertex(pose,quad.vertices[i],quad.vertices[i+1],quad.vertices[i+2]).color(0xff000000|rgb);
        }
    }
}
