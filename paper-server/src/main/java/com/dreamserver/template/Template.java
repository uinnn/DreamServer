package com.dreamserver.template;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** One template file: settings plus optional per-world settings, inheriting from other templates. */
public record Template(String id, String name, String description, List<String> parents,
                       Map<String, Object> settings, Map<String, Map<String, Object>> worlds, File file) {

    public static Template load(final File file) throws java.io.IOException {
        final YamlConfiguration yaml = SettingsFile.read(file);
        final String id = file.getName().substring(0, file.getName().length() - ".yml".length());
        final List<String> parents = yaml.isList("extends") ? yaml.getStringList("extends")
            : yaml.isString("extends") ? List.of(yaml.getString("extends")) : List.of();
        final Map<String, Map<String, Object>> worlds = new LinkedHashMap<>();
        final ConfigurationSection worldsSection = yaml.getConfigurationSection("worlds");
        if (worldsSection != null) {
            for (final String world : worldsSection.getKeys(false)) {
                worlds.put(world, flatten(worldsSection.getConfigurationSection(world)));
            }
        }
        final Map<String, Object> settings = flatten(yaml.getConfigurationSection("settings"));
        settings.remove("paper-world.entities.spawning.item-despawn-rate"); // written by older versions of prison; Paper has no such option
        return new Template(id, yaml.getString("name", id), yaml.getString("description", ""), parents, settings, worlds, file);
    }

    /** Nested YAML sections become dotted keys: {@code block-ticks: {crop-growth: false}} -> {@code block-ticks.crop-growth}. */
    public static Map<String, Object> flatten(final ConfigurationSection section) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (section == null) {
            return out;
        }
        for (final Map.Entry<String, Object> entry : section.getValues(true).entrySet()) {
            if (entry.getValue() != null && !(entry.getValue() instanceof ConfigurationSection)) {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }
}
