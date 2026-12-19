package com.dreamserver.template;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@AllFeatures
class SettingsFileTest {

    private static YamlConfiguration parse(final String text) throws Exception {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    @Test
    void everySettingIsExplained() {
        final Map<String, List<String>> texts = SettingsFile.texts();
        for (final String key : SettingsRegistry.entries().keySet()) {
            assertTrue(texts.containsKey(key) && !texts.get(key).isEmpty(), "dream-settings.txt says nothing about " + key);
            for (int dot = key.lastIndexOf('.'); dot > 0; dot = key.lastIndexOf('.', dot - 1)) assertTrue(texts.containsKey(key.substring(0, dot)), "no text for the section " + key.substring(0, dot));
        }
        for (final String key : texts.keySet()) {
            assertTrue(SettingsRegistry.isKnown(key + ".x") || SettingsRegistry.entries().keySet().stream().anyMatch(k -> k.equals(key) || k.startsWith(key + ".")), "explains what does not exist: " + key);
        }
    }

    @Test
    void nothingChosenMeansNothingSet() throws Exception {
        final YamlConfiguration yaml = parse(SettingsFile.dream("prison", List.of("prison"), Map.of(), Map.of(), Map.of("block-physics.gravity", false), Map.of()));
        assertEquals("prison", yaml.getString("template"));
        assertEquals(Map.of(), Template.flatten(yaml.getConfigurationSection("overrides")));
    }

    @Test
    void removingEveryHashSetsWhatWasShown() throws Exception {
        final String text = SettingsFile.dream("prison", List.of("prison"), Map.of(), Map.of(), Map.of("block-physics.gravity", false), Map.of()).replaceAll("(?m)^( +)#([a-z])", "$1$2");
        final Map<String, Object> values = Template.flatten(parse(text).getConfigurationSection("overrides"));
        assertEquals(SettingsRegistry.entries().keySet(), values.keySet());
        values.put("block-physics.gravity", true);
        SettingsRegistry.entries().forEach((key, entry) -> assertEquals(entry.defaultValue(), SettingsRegistry.coerce(entry.field().getType(), values.get(key)), key));
    }

    @Test
    void whatTheOwnerWroteStays() throws Exception {
        final Map<String, Object> chosen = new LinkedHashMap<>();
        chosen.put("network.send-together", true);
        chosen.put("profiler.web.public-url", "http://1.2.3.4:25565");
        chosen.put("world.pvp", "false");
        chosen.put("block-ticks.disabled-blocks", List.of("minecraft:vine", "minecraft:cactus"));
        chosen.put("gamerules.keep_inventory", true);
        chosen.put("paper-world.entities.behavior.merge-radius.item", 2.5);
        chosen.put("network.typing-mistake", 3);
        chosen.put("unknown.thing", "a: b # c");
        final Map<String, Map<String, Object>> worlds = Map.of("world_nether", Map.of("entities.spawning.monsters", true), "a world", Map.of("world.fixed-time", 6000));
        final String text = SettingsFile.dream("x", List.of("x"), chosen, worlds, Map.of(), Map.of("network.send-together", "my note"));
        final YamlConfiguration yaml = parse(text);
        final Map<String, Object> read = Template.flatten(yaml.getConfigurationSection("overrides"));
        assertEquals(chosen, read);
        assertEquals(6000, yaml.getInt("worlds.a world.world.fixed-time"));
        assertTrue(yaml.getBoolean("worlds.world_nether.entities.spawning.monsters"));
        assertEquals(text, SettingsFile.dream("x", List.of("x"), read, Map.of("world_nether", worlds.get("world_nether"), "a world", worlds.get("a world")), Map.of(), SettingsFile.notes(yaml, "overrides", read.keySet())), "written again, it is the same");
    }

    @Test
    void mistakesNeverLookLikeAnEmptyFile(@TempDir final Path folder) throws Exception {
        final File file = folder.resolve("dream.yml").toFile();
        Files.writeString(file.toPath(), "template: x\n  overrides: {\n");
        assertThrows(IOException.class, () -> SettingsFile.read(file));
    }
}
