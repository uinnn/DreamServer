package com.dreamserver.config;

import com.dreamserver.template.SettingsFile;
import com.dreamserver.template.Template;
import com.dreamserver.template.TemplateManager;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code dream.yml}: which template is active, plus overrides that win over the template.
 * Any setting can also be overridden with {@code -Ddreamserver.<key>=value}.
 */
public final class DreamConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final File FILE = new File(System.getProperty("dreamserver.config", "dream.yml"));
    private static final Set<String> NON_SETTING_PROPERTIES = Set.of(
        "dreamserver.config", "dreamserver.templates", "dreamserver.skipFlagsCheck", "dreamserver.flags", "dreamserver.structureTemplateIdleMinutes"
    );

    // Hot-path copies of the DAB settings (filled by TemplateManager).
    public static boolean dabEnabled = false;
    public static int dabStartDistance = 12;
    public static int dabStartDistanceSquared = 144;
    public static int dabMaxTickInterval = 20;
    public static int dabActivationDistanceMod = 8;

    private static boolean firstLoad = true;

    private DreamConfig() {
    }

    /** Throws when dream.yml or the active template cannot be read: going on without them could even convert the worlds. */
    public static void load() {
        final YamlConfiguration config;
        try {
            config = SettingsFile.read(FILE);
        } catch (final IOException ex) {
            throw new IllegalStateException(ex.getMessage(), ex);
        }
        // Legacy (before templates): dab.* at the top level -> overrides.ai.dab.*
        final ConfigurationSection legacyDab = config.getConfigurationSection("dab");
        if (legacyDab != null) {
            for (final Map.Entry<String, Object> entry : legacyDab.getValues(false).entrySet()) {
                if (!config.isSet("overrides.ai.dab." + entry.getKey())) {
                    config.set("overrides.ai.dab." + entry.getKey(), entry.getValue());
                }
            }
            config.set("dab", null);
        }

        final Map<String, Object> overrides = Template.flatten(config.getConfigurationSection("overrides"));
        final Map<String, Object> written = new LinkedHashMap<>(overrides); // without the -D properties
        for (final String key : System.getProperties().stringPropertyNames()) {
            if (key.startsWith("dreamserver.") && !NON_SETTING_PROPERTIES.contains(key)) {
                String setting = key.substring("dreamserver.".length());
                if (setting.startsWith("dab.")) {
                    setting = "ai." + setting; // legacy property name
                }
                overrides.put(setting, System.getProperty(key));
            }
        }

        final Map<String, Map<String, Object>> worlds = new LinkedHashMap<>();
        final ConfigurationSection worldsSection = config.getConfigurationSection("worlds");
        if (worldsSection != null) {
            for (final String world : worldsSection.getKeys(false)) {
                worlds.put(world, Template.flatten(worldsSection.getConfigurationSection(world)));
            }
        }

        TemplateManager.load(config.getString("template", "vanilla"), overrides, worlds);
        TemplateManager.writeDream(FILE, config, config.getString("template", "vanilla"), written, worlds);
        com.dreamserver.world.DreamApi.install(); // before any plugin
        com.dreamserver.profiler.ProfilerModules.install();
        LOGGER.info("Loaded {} (template: {})", FILE.getName(), TemplateManager.activeTemplate());
        TemplateManager.logSummary();
        com.dreamserver.storage.RegionStorage.loadGlobal();
        if (firstLoad) {
            firstLoad = false;
            com.dreamserver.storage.RegionStorage.convertOnStartup();
        }
    }

    /** Changes the active template in dream.yml (used by /dream template use). */
    public static void setTemplate(final String template) throws IOException {
        final YamlConfiguration config = SettingsFile.read(FILE);
        config.set("template", template);
        config.save(FILE);
    }
}
