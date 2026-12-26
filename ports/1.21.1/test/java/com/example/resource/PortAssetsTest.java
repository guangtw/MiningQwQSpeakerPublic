package com.example.resource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;
import org.junit.Test;
import static org.junit.Assert.*;

public class PortAssetsTest {
    private static JsonObject json(ZipFile jar, String path) throws IOException {
        var entry = jar.getEntry(path);
        assertNotNull(path, entry);
        try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    @Test public void shipsLegacyItemModelsAndCoreShader() throws IOException {
        try (var jar = new ZipFile(System.getProperty("miningqwq.packagedJar"))) {
            var metadata = json(jar, "fabric.mod.json");
            assertEquals("1.21.1", metadata.getAsJsonObject("depends").get("minecraft").getAsString());
            var assets = "assets/miningqwq/";
            for (String id : new String[]{"stage_lamp", "music_console", "remote_controller", "web_screen",
                    "scaffold", "line_array_speaker", "surround_speaker", "subwoofer", "tweeter"}) {
                var model = json(jar, assets + "models/item/" + id + ".json");
                assertEquals(id, "builtin/entity", model.get("parent").getAsString());
                if (!id.equals("scaffold")) assertTrue(id, model.has("display"));
                assertNull(jar.getEntry(assets + "items/" + id + ".json"));
            }
            var shader = json(jar, assets + "shaders/core/wire_coverage.json");
            assertEquals("miningqwq:wire_coverage", shader.get("vertex").getAsString());
            assertEquals("miningqwq:wire_coverage", shader.get("fragment").getAsString());
        }
    }
}
