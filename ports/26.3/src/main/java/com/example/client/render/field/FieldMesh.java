package com.example.client.render.field;

import com.example.client.render.FieldSurfaces;
import com.google.gson.*;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import org.lwjgl.system.MemoryUtil;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Consumer;

public final class FieldMesh implements ResourceManagerReloadListener {
    static final FieldMesh INSTANCE = new FieldMesh();
    record Mesh(List<Quad> solid, List<Quad> wires, float[] wireBounds, float[] bounds, Surface surface) {
        Mesh(List<Quad> solid, List<Quad> wires, float[] wireBounds, float[] bounds) {
            this(solid, wires, wireBounds, bounds, new Surface(solid));
        }

        int vertexCount() {
            return Math.multiplyExact(4, Math.addExact(solid.size(), wires.size()));
        }

        void emitLocal(VertexConsumer out) {
            var pose = new PoseStack().last();
            var position = new Vector3f();
            var normal = new Vector3f();
            for (Quad q : solid) emit(q, pose, out, q.rgb, position, normal);
            for (Quad q : wires) emit(q, pose, out, q.rgb, position, normal);
        }

        // One vec4 per authored quad. The shader uses its normal for diffuse lighting and
        // the pigment's high byte to enable direct sunlight on framed solid faces only.
        void writeFaceLighting(ByteBuffer bytes) {
            writeFaceLighting(bytes, solid, true);
            writeFaceLighting(bytes, wires, false);
        }

        private static void writeFaceLighting(ByteBuffer bytes, List<Quad> quads, boolean solid) {
            for (Quad q : quads) {
                var normal = q.light;
                bytes.putFloat(normal == null ? q.side.x : normal.nx)
                        .putFloat(normal == null ? q.side.y : normal.ny)
                        .putFloat(normal == null ? q.side.z : normal.nz)
                        .putInt(q.rgb | (solid && normal != null ? 0xff000000 : 0));
            }
        }

        GpuBuffer uploadFaceLighting() {
            var bytes = MemoryUtil.memAlloc(Math.multiplyExact(vertexCount(), Integer.BYTES));
            try {
                writeFaceLighting(bytes);
                bytes.flip();
                return RenderSystem.getDevice().createBuffer(() -> "FIELD shader face lighting", GpuBuffer.USAGE_VERTEX, bytes);
            } finally {
                MemoryUtil.memFree(bytes);
            }
        }
    }

    static final class Surface {
        private final List<Quad> faces;
        GpuBuffer buffer;

        Surface(List<Quad> faces) { this.faces = faces; }
        int indexCount() { return faces.size() * 6; }

        void upload() {
            if (buffer != null) return;
            var vertices = MemoryUtil.memAlloc(Math.multiplyExact(faces.size(), 4 * FieldWorldGeometry.FORMAT.getVertexSize()));
            try {
                for (Quad face : faces) {
                    var normal = face.light;
                    float x = normal == null ? face.side.x : normal.nx;
                    float y = normal == null ? face.side.y : normal.ny;
                    float z = normal == null ? face.side.z : normal.nz;
                    for (int i = 0; i < 12; i += 3) {
                        vertices.putFloat(face.vertices[i]).putFloat(face.vertices[i+1]).putFloat(face.vertices[i+2]);
                        vertices.put((byte)(face.rgb >>> 16)).put((byte)(face.rgb >>> 8)).put((byte)face.rgb)
                                .put((byte)(normal == null ? 0 : 255));
                        vertices.putFloat(x).putFloat(y).putFloat(z);
                    }
                }
                vertices.flip();
                buffer = RenderSystem.getDevice().createBuffer(() -> "FIELD static mesh", GpuBuffer.USAGE_VERTEX, vertices);
            } finally {
                MemoryUtil.memFree(vertices);
            }
        }

        void close() {
            if (buffer != null) buffer.close();
            buffer = null;
        }
    }

    void releaseGpuBuffers() {
        FieldRenderers.releaseWorldBuffers();
        for (var mesh : meshes.values()) mesh.surface.close();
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

    private enum Side {
        NORTH(0,0,-1, 0,2,3,1), SOUTH(0,0,1, 4,5,7,6), WEST(-1,0,0, 0,4,6,2),
        EAST(1,0,0, 1,3,7,5), DOWN(0,-1,0, 0,1,5,4), UP(0,1,0, 2,6,7,3);
        final int[] corners;
        final int x, y, z;
        Side(int x, int y, int z, int... corners) { this.x=x; this.y=y; this.z=z; this.corners = corners; }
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
    public void onResourceManagerReload(ResourceManager manager) {
        Map<String, Mesh> loaded = new HashMap<>();
        Map<String, CabinetDriverParts> driverParts = new HashMap<>();
        Map<String, MicHardware.Parts<Quad>> panels = new HashMap<>();
        Map<String, MicHardware<Quad>> hardware = new HashMap<>();
        List<Quad> lenses = new ArrayList<>(1);
        var resources = manager.listResources("field_meshes",
                id -> id.getNamespace().equals("miningqwq") && id.getPath().endsWith(".json"));
        resources.forEach((id, resource) -> {
            List<Quad> solid = new ArrayList<>(), wires = new ArrayList<>();
            int headStart=-1;
            var parts = new CabinetDriverParts();
            String path = id.getPath();
            String name = path.substring("field_meshes/".length(), path.length()-5);
            var panel = MicHardware.panel(name) && manager.getResourceStack(id).size()==1 ? new MicHardware.Parts<Quad>() : null;
            if (panel != null) panels.put(name, panel);
            boolean handset = name.equals("block/stage_microphone") && manager.getResourceStack(id).size()==1;
            try (Reader reader = resource.openAsReader()) {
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
                loaded.put("mount/"+name, new Mesh(bracket,List.of(),wireBounds(List.of()),wireBounds(bracket)));
                solid=solid.subList(headStart,solid.size());
            }
            List<Quad> faces = List.copyOf(solid);
            if (isCabinet(name) && manager.getResourceStack(id).size() == 1) driverParts.put(name, parts);
            loaded.put(name, new Mesh(faces, List.copyOf(wires), wireBounds(wires), wireBounds(faces)));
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
                    new Mesh(faces, fine.wires, fine.wireBounds, fine.bounds));
        }
        releaseGpuBuffers();
        for (var panel : panels.entrySet()) {
            for (var prefix : List.of("", "mid/")) {
                String id = prefix + panel.getKey();
                Mesh model = loaded.get(id);
                if (model == null) continue;
                var layout = panel.getValue().assemble(id, model.solid, (key, quads) ->
                        loaded.put(key, new Mesh(quads, List.of(), wireBounds(List.of()), wireBounds(quads))), FieldMesh::indicator);
                if (layout != null) hardware.put(id, layout);
            }
        }
        transmitter = lenses.size()==1 ? lenses.getFirst() : null;
        controls = Map.copyOf(hardware);
        meshes = Map.copyOf(loaded);
    }


    void extents(String id, Consumer<Vector3fc> accept) {
        Mesh mesh = meshes.get(id);
        if (mesh == null) {
            for (int i = 0; i < 8; i++)
                accept.accept(new Vector3f(i & 1, (i >>> 1) & 1, (i >>> 2) & 1));
            return;
        }
        for (float[] corners : List.of(mesh.bounds, mesh.wireBounds)) {
            for (int i = 0; i < corners.length; i += 3)
                accept.accept(new Vector3f(corners[i], corners[i+1], corners[i+2]));
        }
    }

    private static boolean isCabinet(String id) {
        return CabinetDetail.hasDetailLevels(id);
    }

    void submitTransmitter(PoseStack matrices, SubmitNodeCollector collector) {
        var lens=transmitter;
        if (lens!=null) collector.submitCustomGeometry(matrices, FieldSurfaces.opaqueMesh(), (pose, out) ->
                emit(lens,pose,out,0x58ff9f,new Vector3f(),new Vector3f()));
    }

    void submitControls(String id, com.example.stagelink.MicMeter state, PoseStack matrices,
                        SubmitNodeCollector collector, float[] diffuse, float illumination, float direct,
                        CameraRenderState camera) {
        var panel = controls.get(id);
        if (panel == null) {
            submit(id, matrices, collector, diffuse, illumination, direct, camera);
            return;
        }
        panel.draw(state, (key, y, z) -> {
            matrices.pushPose();
            matrices.translate(0f, y, z);
            submit(key, matrices, collector, diffuse, illumination, direct, camera);
            matrices.popPose();
        });
        if (panel.illuminated(state)) collector.submitCustomGeometry(matrices, FieldSurfaces.opaqueMesh(), (pose, out) -> {
            var position = new Vector3f();
            var normal = new Vector3f();
            panel.lights(state, (q, rgb) -> emit(q, pose, out, rgb, position, normal));
        });
    }

    Mesh selectMesh(String id) {
        var mesh = meshes.get(id);
        if (mesh == null && (id.startsWith("far/") || id.startsWith("mid/"))) return meshes.get(id.substring(4));
        return mesh;
    }

    void submit(String id, PoseStack matrices, SubmitNodeCollector collector, float[] diffuse,
                float illumination, float direct, CameraRenderState camera) {
        final Mesh mesh = selectMesh(id);
        if (mesh == null) return;
        var white = FieldSurfaces.WHITE;
        boolean pack = camera != null && WireCoverage.SHADER_PACK.getAsBoolean();
        if (pack && (isCabinet(id) || id.endsWith("/stage_lamp")) && mesh.vertexCount() > 0 && IrisCabinetRenderer.trySubmit(collector, mesh,
                mesh.vertexCount(), matrices.last().pose(), diffuse, illumination, direct,
                mesh::uploadFaceLighting, mesh::emitLocal)) return;
        boolean useWorldGeometry = camera != null && !pack;
        if (useWorldGeometry && !mesh.solid.isEmpty()) {
            FieldWorldGeometry.submit(collector, mesh.surface, matrices.last().pose(), diffuse, illumination, direct);
        }
        WireCoverage coverage = useWorldGeometry && !mesh.wires.isEmpty()
                ? WireCoverage.forCamera(camera, matrices.last().pose()) : null;
        boolean filtered = coverage != null && (coverage.inFront(mesh.wireBounds, .001f)
                || mesh.wires.stream().allMatch(quad -> coverage.inFront(quad.vertices, .0001f)));
        if (!useWorldGeometry || (!filtered && !mesh.wires.isEmpty())) {
            collector.submitCustomGeometry(matrices, FieldSurfaces.opaqueMesh(), (pose, out) -> {
                var position = new Vector3f();
                var normal = new Vector3f();
                if (!useWorldGeometry) {
                    for (Quad quad : mesh.solid) {
                        float shade = quad.light == null ? diffuse[quad.side.ordinal()] : quad.light.lit(diffuse, direct);
                        emit(quad, pose, out, color(quad.rgb, shade * illumination), position, normal);
                    }
                }
                if (!filtered) {
                    for (Quad quad : mesh.wires) {
                        float shade = quad.light == null ? diffuse[quad.side.ordinal()] : quad.light.sample(diffuse);
                        emit(quad, pose, out, color(quad.rgb, shade * illumination), position, normal);
                    }
                }
            });
        }
        if (filtered) collector.submitCustomGeometry(matrices, RenderTypes.beaconBeam(white, true), (pose, out) -> {
            var normal = new Vector3f();
            for (Quad quad : mesh.wires) {
                float shade = quad.light == null ? diffuse[quad.side.ordinal()] : quad.light.sample(diffuse);
                coverage.draw(quad.vertices, quad.side == Side.SOUTH || quad.side == Side.DOWN,
                        color(quad.rgb, shade * illumination), out, faceNormal(quad, pose, normal));
            }
        });
    }
    private static int color(int rgb, float shade) {
        return Math.min(255,Math.round((rgb >> 16)*shade))<<16
                | Math.min(255,Math.round((rgb >> 8 & 255)*shade))<<8
                | Math.min(255,Math.round((rgb & 255)*shade));
    }

    private static Vector3f faceNormal(Quad quad, PoseStack.Pose pose, Vector3f result) {
        var framed = quad.light;
        return framed == null ? pose.transformNormal(quad.side.x, quad.side.y, quad.side.z, result)
                : pose.transformNormal(framed.nx, framed.ny, framed.nz, result);
    }

    private static void emit(Quad quad, PoseStack.Pose pose, VertexConsumer out, int rgb, Vector3f position, Vector3f normal) {
        faceNormal(quad, pose, normal);
        for (int corner = 0; corner < 4; corner++) {
            int i = corner * 3;
            pose.pose().transformPosition(quad.vertices[i], quad.vertices[i+1], quad.vertices[i+2], position);
            FieldSurfaces.vertex(out, position, 0xff000000 | rgb, corner == 1 || corner == 2 ? 1 : 0, corner >= 2 ? 1 : 0, normal);
        }
    }
}
