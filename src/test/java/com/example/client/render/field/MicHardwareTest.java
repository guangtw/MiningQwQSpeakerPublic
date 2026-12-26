package com.example.client.render.field;

import com.example.stagelink.MicMeter;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.Assert.*;

public class MicHardwareTest {
    private static List<Object> load(String name, CabinetDriverParts lod, MicHardware.Parts<Object> parts) throws IOException {
        String path = "/assets/miningqwq/field_meshes/" + name + ".json";
        List<Object> faces = new ArrayList<>();
        try (var stream = MicHardwareTest.class.getResourceAsStream(path)) {
            assertNotNull(path, stream);
            var boxes = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonArray();
            for (var element : boxes) {
                var box = element.getAsJsonObject();
                var label = box.get("name").getAsString();
                lod.mark(label, faces.size());
                parts.box(label);
                for (var face : box.getAsJsonArray("faces")) {
                    var quad = new Object();
                    parts.face(quad, face.getAsString().equals("north"));
                    faces.add(quad);
                }
            }
        }
        return faces;
    }

    @Test public void bothDetailLevelsKeepEveryPartAndLightOnlyTheExpectedInput() throws Exception {
        var muted = new MicMeter(MicMeter.UNITY & ~(127<<7), 101<<7, 100);
        for (String id : List.of("block/mic_mixer", "block/mic_receiver")) {
            var near = new CabinetDriverParts();
            var far = new CabinetDriverParts();
            var parts = new MicHardware.Parts<Object>();
            var fine = load(id, near, parts);
            var coarse = load("far/" + id, far, new MicHardware.Parts<>());
            var middle = near.intermediate(fine, far, coarse);
            assertFalse(id, middle.isEmpty());
            assertTrue(id, middle.size() < fine.size());
            for (var faces : List.of(fine, middle)) {
                Map<String,List<Object>> fixed = new HashMap<>();
                var layout = parts.assemble(id, faces, fixed::put, q -> q);
                assertNotNull(id, layout);
                assertFalse(layout.illuminated(MicMeter.IDLE));
                assertTrue(layout.illuminated(muted));
                List<Integer> colors = new ArrayList<>();
                layout.lights(muted, (q, rgb) -> colors.add(rgb));
                if (id.endsWith("mixer")) {
                    Set<Object> used = new HashSet<>();
                    layout.draw(muted, (key, y, z) -> {
                        for (Object q : fixed.get(key)) assertTrue(used.add(q));
                        if (key.startsWith("slider1/")) {
                            assertEquals(-4.315/16, -Math.hypot(y,z), 1e-6);
                            assertEquals(Math.tan(.119), y / z, 1e-5);
                            assertTrue(z < 0);
                        } else {
                            assertEquals(0, y, 1e-6);
                            assertEquals(0, z, 1e-6);
                        }
                    });
                    assertEquals(new HashSet<>(faces), used);
                    assertEquals(6, fixed.size());
                    assertEquals(List.of(0x87ffe0, 0xff6651, 0x87ffe0), colors);
                } else {
                    assertTrue(fixed.isEmpty());
                    assertEquals(8, colors.size());
                }
                colors.clear();
                layout.lights(new MicMeter(MicMeter.UNITY, 101|101<<7|101<<14|101<<21, 100),
                        (q, rgb) -> colors.add(rgb));
                assertEquals(id.endsWith("mixer") ? 25 : 60, colors.size());
            }
        }
    }
}
