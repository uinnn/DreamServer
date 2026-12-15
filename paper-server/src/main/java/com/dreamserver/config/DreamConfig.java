package com.dreamserver.config;

import java.io.File;
import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DreamServer settings, read from {@code dream.yml} in the server directory.
 * Everything that changes vanilla behaviour is disabled by default.
 */
public final class DreamConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final File FILE = new File(System.getProperty("dreamserver.config", "dream.yml"));

    // Dynamic activation of brain: AI of mobs far from players runs less often.
    public static boolean dabEnabled = false;
    public static int dabStartDistance = 12;
    public static int dabStartDistanceSquared = 144;
    public static int dabMaxTickInterval = 20;
    public static int dabActivationDistanceMod = 8;

    private DreamConfig() {
    }

    public static void load() {
        final YamlConfiguration config = YamlConfiguration.loadConfiguration(FILE);
        config.options().setHeader(java.util.List.of(
            "DreamServer configuration.",
            "Options that change vanilla behaviour are disabled by default."
        ));

        dabEnabled = getBoolean(config, "dab.enabled", false);
        dabStartDistance = getInt(config, "dab.start-distance", 12);
        dabStartDistanceSquared = dabStartDistance * dabStartDistance;
        dabMaxTickInterval = Math.max(1, getInt(config, "dab.max-tick-interval", 20));
        dabActivationDistanceMod = Math.max(0, Math.min(30, getInt(config, "dab.activation-dist-mod", 8)));
        config.setComments("dab", java.util.List.of(
            "Dynamic activation of brain: mobs farther than start-distance from every player",
            "run goal selection and brain sensors/behaviour starts less often.",
            "interval = clamp(distanceSquared >> activation-dist-mod, 1, max-tick-interval)"
        ));

        try {
            config.save(FILE);
        } catch (final IOException ex) {
            LOGGER.warn("Could not save {}", FILE, ex);
        }
        LOGGER.info("Loaded {} (dab: {})", FILE.getName(), dabEnabled);
    }

    private static boolean getBoolean(final YamlConfiguration config, final String path, final boolean def) {
        config.addDefault(path, def);
        if (!config.isSet(path)) {
            config.set(path, def);
        }
        final String override = System.getProperty("dreamserver." + path);
        return override != null ? Boolean.parseBoolean(override) : config.getBoolean(path, def);
    }

    private static int getInt(final YamlConfiguration config, final String path, final int def) {
        config.addDefault(path, def);
        if (!config.isSet(path)) {
            config.set(path, def);
        }
        final Integer override = Integer.getInteger("dreamserver." + path);
        return override != null ? override : config.getInt(path, def);
    }
}
