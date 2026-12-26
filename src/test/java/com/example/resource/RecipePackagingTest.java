package com.example.resource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RecipePackagingTest {
    @Test
    public void packagedDevicesHaveRecipesUnlocksAndBlockDrops() throws Exception {
        Map<String, String> recipes = Map.of(
                "line_array_speaker", "line_array_speaker",
                "music_console", "music_console",
                "scaffold", "scaffold",
                "stage_lamp", "stage_lamp",
                "speaker", "surround_speaker",
                "subwoofer", "subwoofer", "tweeter", "tweeter", "remote_controller", "remote_controller",
                "web_screen", "web_screen");

        String packagedJar = System.getProperty("miningqwq.packagedJar");
        assertNotNull("Gradle must provide the remapped mod JAR", packagedJar);
        try (ZipFile jar = new ZipFile(packagedJar)) {
            for (var recipe : recipes.entrySet()) {
                String filename = recipe.getKey() + ".json";
                String path = "data/miningqwq/recipe/" + filename;
                var entry = jar.getEntry(path);
                assertNotNull(path, entry);
                String unlock = "data/miningqwq/advancement/recipes/" + filename;
                assertNotNull(unlock, jar.getEntry(unlock));
                if (!recipe.getKey().equals("remote_controller")) {
                    String loot = "data/miningqwq/loot_table/blocks/" + recipe.getValue() + ".json";
                    assertNotNull(loot, jar.getEntry(loot));
                    if (recipe.getKey().equals("stage_lamp")) {
                        try (var input=jar.getInputStream(jar.getEntry(loot))) {
                            var body=new String(input.readAllBytes(),StandardCharsets.UTF_8);
                            assertTrue(body.contains("minecraft:copy_custom_data"));
                            for (String field : java.util.List.of("Program","Sequence","Pitch","SavedSteps"))
                                assertTrue(field,body.contains(field));
                        }
                    }
                }
                assertNull(jar.getEntry("data/miningqwq/recipes/" + filename));
                try (InputStream input = jar.getInputStream(entry);
                     var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                    assertEquals(path, "minecraft:crafting_shaped", json.get("type").getAsString());
                    JsonObject result = json.getAsJsonObject("result");
                    assertEquals(path, "miningqwq:" + recipe.getValue(), result.get("id").getAsString());
                    assertEquals(path, recipe.getKey().equals("scaffold") ? 8 : 1, result.get("count").getAsInt());
                    for (var ingredient : json.getAsJsonObject("key").entrySet()) {
                        var value = ingredient.getValue();
                        assertTrue(path + " ingredient " + ingredient.getKey(),
                                value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                                        && (value.getAsString().startsWith("minecraft:") || value.getAsString().equals("miningqwq:surround_speaker")));
                    }
                }
            }
        }
    }
}
