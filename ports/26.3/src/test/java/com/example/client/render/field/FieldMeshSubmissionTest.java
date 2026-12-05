package com.example.client.render.field;

import com.example.client.render.IrisTerrainFixture;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.joml.Vector3f;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class FieldMeshSubmissionTest {
    @Test public void everyAuthoredMeshAndGeneratedDetailLevelSerializesUsingItsRealVertexFormat() {
        var info = new PackLocationInfo("miningqwq", Component.literal("FIELD"), PackSource.DEFAULT, Optional.empty());
        var pack = new PathPackResources(info, Path.of("src/main/resources"));
        var geometry = new FieldMesh();
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack))) {
            geometry.onResourceManagerReload(resources);
            var names = new ArrayList<String>();
            for (var id : resources.listResources("field_meshes", id -> id.getNamespace().equals("miningqwq")
                    && id.getPath().endsWith(".json")).keySet()) {
                String path = id.getPath();
                String mesh = path.substring("field_meshes/".length(), path.length()-5);
                names.add(mesh);
                if (mesh.startsWith("far/")) names.add("mid/" + mesh.substring(4));
            }
            assertTrue(names.containsAll(List.of("block/web_screen", "block/music_console", "block/line_array_speaker",
                    "mid/block/line_array_speaker", "far/block/line_array_speaker", "item/remote_controller")));
            var vertices = new AtomicInteger();
            var collector = vertexRecorder(vertices);
            for (var name : names) {
                vertices.set(0);
                geometry.submit(name, new PoseStack(), collector, new float[]{1,1,1,1,1,1,1,1,1}, 1, 1, null);
                assertTrue("empty or missing mesh " + name, vertices.get() >= 4);
                var corners = new ArrayList<Vector3f>();
                geometry.extents(name, point -> corners.add(new Vector3f(point)));
                assertTrue("missing or invalid extent for " + name,
                        corners.size() >= 8 && corners.stream().allMatch(Vector3f::isFinite));
            }
        }
    }

    @Test public void worldInstancesReuseGeometryAcrossLightAndPoseChangesUntilAssetReload() {
        var info = new PackLocationInfo("miningqwq", Component.literal("FIELD"), PackSource.DEFAULT, Optional.empty());
        var pack = new PathPackResources(info, Path.of("src/main/resources"));
        var geometry = new FieldMesh();
        var nodes = new ArrayList<FieldWorldGeometry.Instance>();
        var collector = (SubmitNodeCollector) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SubmitNodeCollector.class}, (proxy, method, args) -> {
                    assertEquals("the world pass must not rewrite this solid cabinet into a CPU buffer", "submitCustom", method.getName());
                    nodes.add((FieldWorldGeometry.Instance) args[1]);
                    return null;
                });
        var matrices = new PoseStack();
        var camera = new net.minecraft.client.renderer.state.level.CameraRenderState();
        var scene = new float[]{1,1,1,1,1,1,1,1,1};
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack))) {
            geometry.onResourceManagerReload(resources);
            geometry.submit("block/music_console", matrices, collector, scene, .2f, .4f, camera);
            matrices.translate(3, 2, 1);
            geometry.submit("block/music_console", matrices, collector, scene, .9f, .1f, camera);
            assertSame(nodes.getFirst().geometry(), nodes.getLast().geometry());
            assertNotEquals(nodes.getFirst().light(), nodes.getLast().light());
            assertEquals(0, nodes.getFirst().model().m30(), 0);
            assertEquals(3, nodes.getLast().model().m30(), 0);
            var vertices = new AtomicInteger();
            geometry.submit("block/music_console", matrices, vertexRecorder(vertices), scene, .2f, .4f, null);
            assertEquals(vertices.get()/4*6, nodes.getFirst().geometry().indexCount());
            geometry.onResourceManagerReload(resources);
            geometry.submit("block/music_console", matrices, collector, scene, .2f, .4f, camera);
            assertNotSame(nodes.getFirst().geometry(), nodes.getLast().geometry());
        }
    }

    @Test public void shaderPackHandAndWorldMeshesSupplyNormalsAndTangentUvs() {
        var info = new PackLocationInfo("miningqwq", Component.literal("FIELD"), PackSource.DEFAULT, Optional.empty());
        var pack = new PathPackResources(info, Path.of("src/main/resources"));
        var geometry = new FieldMesh();
        var format = IrisTerrainFixture.FORMAT;
        var submitted = new AtomicInteger();
        var collector = IrisTerrainFixture.collector(mesh -> {
            var bytes = mesh.vertexBuffer();
            int stride = format.getVertexSize(), normal = format.getElement("Normal").offset();
            int uv = format.getElement("UV0").offset();
            for (int i = 0; i < mesh.drawState().vertexCount(); i += 4) {
                int first = i * stride, second = first + stride, third = second + stride;
                var a = new Vector3f(first, bytes);
                var b = new Vector3f(second, bytes).sub(a);
                var c = new Vector3f(third, bytes).sub(a);
                var expected = b.cross(c);
                if (expected.lengthSquared() < 1e-12f) continue;
                expected.normalize();
                var packed = new Vector3f(bytes.get(first+normal), bytes.get(first+normal+1), bytes.get(first+normal+2)).div(127);
                assertTrue("shader must see the transformed face normal", expected.dot(packed) > .98f);
                float u = bytes.getFloat(first+uv), v = bytes.getFloat(first+uv+4);
                float det = (bytes.getFloat(second+uv)-u)*(bytes.getFloat(third+uv+4)-v)
                        - (bytes.getFloat(third+uv)-u)*(bytes.getFloat(second+uv+4)-v);
                assertTrue("normal map tangent basis must be defined", Math.abs(det) > .01f);
            }
            submitted.addAndGet(mesh.drawState().vertexCount());
        });
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack))) {
            geometry.onResourceManagerReload(resources);
            var matrices = new PoseStack();
            matrices.rotateDegrees(com.mojang.math.Axis.YP, 35);
            for (String name : List.of("block/line_array_speaker", "block/subwoofer", "block/surround_speaker",
                    "block/music_console", "block/tweeter", "item/remote_controller")) {
                submitted.set(0);
                geometry.submit(name, matrices, collector, new float[]{1,1,1,1,1,1,1,1,1}, 1, 1, null);
                assertTrue(name, submitted.get() > 0);
            }
        }
    }

    private static SubmitNodeCollector vertexRecorder(AtomicInteger count) {
        return (SubmitNodeCollector) Proxy.newProxyInstance(FieldMeshSubmissionTest.class.getClassLoader(),
                new Class<?>[]{SubmitNodeCollector.class}, (proxy, method, args) -> {
                    assertEquals("submitCustomGeometry", method.getName());
                    var pose = (PoseStack)args[0];
                    var layer = (RenderType)args[1];
                    var draw = (SubmitNodeCollector.CustomGeometryRenderer)args[2];
                    try (var storage = new ByteBufferBuilder(4096)) {
                        var buffer = new BufferBuilder(storage, layer.primitiveTopology(), layer.format());
                        draw.render(pose.last(), buffer);
                        try (var geometry = buffer.buildOrThrow()) {
                            int vertices = geometry.drawState().vertexCount();
                            assertEquals("incomplete quad", 0, vertices % 4);
                            count.addAndGet(vertices);
                        }
                    }
                    return null;
                });
    }
}
