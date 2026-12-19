package com.dreamserver.template;

import com.dreamserver.config.DreamConfig;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.GameRule;
import org.bukkit.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads templates from {@code templates/}, resolves inheritance and applies the result.
 *
 * <p>Priority, lowest first: built-in defaults (vanilla behaviour) &lt; parent templates &lt; the active
 * template &lt; {@code dream.yml overrides} &lt; per-world sections (template, then dream.yml).</p>
 */
public final class TemplateManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    public static final File DIRECTORY = new File(System.getProperty("dreamserver.templates", "templates"));

    private static final Map<String, Template> TEMPLATES = new TreeMap<>();
    private static String activeTemplate = "vanilla";
    private static List<String> chain = List.of();
    /** What the active template says, with its parents and without dream.yml. */
    private static Map<String, Object> templateValues = new LinkedHashMap<>();
    private static Map<String, Object> resolved = new LinkedHashMap<>();
    private static Map<String, Map<String, Object>> resolvedWorlds = new LinkedHashMap<>();
    private static final List<String> WARNINGS = new ArrayList<>();
    private static boolean globalBridgeApplied;
    /** Values that win over everything while the server runs and are never written: time profiles and setting tests. */
    private static Map<String, Object> temporary = Map.of();
    private static boolean globalsLoaded;

    private TemplateManager() {
    }

    public static synchronized void load(final String templateName, final Map<String, Object> overrides, final Map<String, Map<String, Object>> worldOverrides) {
        BuiltinTemplates.writeMissing(DIRECTORY);
        final Map<String, Template> before = new TreeMap<>(TEMPLATES);
        final List<String> problems = new ArrayList<>();
        TEMPLATES.clear();
        final File[] files = DIRECTORY.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files != null) {
            for (final File file : files) {
                try {
                    final Template template = Template.load(file);
                    TEMPLATES.put(template.id(), template);
                } catch (final Exception ex) {
                    problems.add(ex.getMessage());
                    if (file.getName().equals(templateName + ".yml")) { // the one in use
                        TEMPLATES.clear();
                        TEMPLATES.putAll(before);
                        throw new IllegalStateException(ex.getMessage(), ex);
                    }
                }
            }
        }
        WARNINGS.clear();
        WARNINGS.addAll(problems);

        String name = templateName == null || templateName.isBlank() ? "vanilla" : templateName;
        if (!TEMPLATES.containsKey(name)) {
            WARNINGS.add("template '" + name + "' not found in " + DIRECTORY + ", using vanilla");
            name = "vanilla";
        }
        activeTemplate = name;

        final List<String> order = new ArrayList<>();
        linearize(name, new ArrayDeque<>(), order);
        chain = List.copyOf(order);

        final Map<String, Object> settings = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> worlds = new LinkedHashMap<>();
        for (final String id : order) {
            final Template template = TEMPLATES.get(id);
            settings.putAll(template.settings());
            template.worlds().forEach((world, values) -> worlds.computeIfAbsent(world, w -> new LinkedHashMap<>()).putAll(values));
        }
        templateValues = new LinkedHashMap<>(settings);
        settings.putAll(overrides);
        settings.putAll(temporary);
        worldOverrides.forEach((world, values) -> worlds.computeIfAbsent(world, w -> new LinkedHashMap<>()).putAll(values));

        validate(settings, "settings");
        worlds.forEach((world, values) -> validate(values, "worlds." + world));
        resolved = settings;
        resolvedWorlds = worlds;
        globalBridgeApplied = false;

        final GlobalSettings global = new GlobalSettings();
        SettingsRegistry.apply(global, true, settings, WARNINGS);
        copyGlobal(global);
    }

    /** Writes dream.yml and the templates again, with every setting explained and the values their owner chose. */
    public static synchronized void writeDream(final File file, final org.bukkit.configuration.file.YamlConfiguration yaml, final String template, final Map<String, Object> overrides, final Map<String, Map<String, Object>> worlds) {
        SettingsFile.write(file, SettingsFile.dream(template, TEMPLATES.keySet(), overrides, worlds, templateValues, SettingsFile.notes(yaml, "overrides", overrides.keySet())));
        for (final Template each : TEMPLATES.values()) {
            final List<String> order = new ArrayList<>();
            final int warnings = WARNINGS.size();
            linearize(each.id(), new ArrayDeque<>(), order);
            while (WARNINGS.size() > warnings) WARNINGS.remove(WARNINGS.size() - 1); // only those of the active one matter
            final Map<String, Object> inherited = new LinkedHashMap<>();
            for (final String id : order) if (!id.equals(each.id())) inherited.putAll(TEMPLATES.get(id).settings());
            try {
                SettingsFile.write(each.file(), SettingsFile.template(each, inherited, SettingsFile.notes(SettingsFile.read(each.file()), "settings", each.settings().keySet())));
            } catch (final java.io.IOException ex) {
                LOGGER.warn("Could not write {}", each.file(), ex);
            }
        }
    }

    /** Depth-first, parents before children, each template once; cycles are reported and cut. */
    private static void linearize(final String id, final Deque<String> path, final List<String> out) {
        if (out.contains(id)) {
            return;
        }
        if (path.contains(id)) {
            WARNINGS.add("inheritance cycle: " + String.join(" -> ", path) + " -> " + id);
            return;
        }
        final Template template = TEMPLATES.get(id);
        if (template == null) {
            WARNINGS.add("template '" + (path.isEmpty() ? id : path.peekLast()) + "' extends unknown template '" + id + "'");
            return;
        }
        path.addLast(id);
        for (final String parent : template.parents()) {
            linearize(parent, path, out);
        }
        path.removeLast();
        out.add(id);
    }

    private static void validate(final Map<String, Object> values, final String where) {
        for (final String key : values.keySet()) {
            if (!SettingsRegistry.isKnown(key)) {
                WARNINGS.add(where + ": unknown setting '" + key + "' (see /dream template settings)");
            }
        }
    }

    private static void copyGlobal(final GlobalSettings from) {
        try {
            for (final SettingsRegistry.Entry entry : SettingsRegistry.entries().values()) {
                if (!entry.global()) continue;
                final Object value = entry.field().get(from);
                // Storage format and the like are in use by open files: a reload must never switch them under a running server
                if (globalsLoaded && entry.meta().restart()) {
                    if (!value.equals(entry.field().get(GlobalSettings.INSTANCE))) WARNINGS.add(entry.key() + " changed to " + value + ": it only takes effect after a restart");
                    continue;
                }
                entry.field().set(GlobalSettings.INSTANCE, value);
            }
        } catch (final ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
        globalsLoaded = true;
        DreamConfig.dabEnabled = from.dabEnabled;
        DreamConfig.dabStartDistance = from.dabStartDistance;
        DreamConfig.dabStartDistanceSquared = from.dabStartDistance * from.dabStartDistance;
        DreamConfig.dabMaxTickInterval = Math.max(1, from.dabMaxTickInterval);
        DreamConfig.dabActivationDistanceMod = Math.max(0, Math.min(30, from.dabActivationDistanceMod));
    }

    /** A world is being created: nothing has opened its region files yet, so storage can still be converted. */
    public static void loadWorld(final ServerLevel level) {
        applyWorld(level);
        com.dreamserver.storage.LucidChunks.onWorldLoad(level);
        com.dreamserver.storage.LucidConversion.onWorldLoad(level);
    }

    /** Resolves and installs the settings of one world. Called when a world is created and on reload. */
    private static synchronized void applyWorld(final ServerLevel level) {
        final String worldName = level.getWorld().getName();
        final Map<String, Object> values = new LinkedHashMap<>(resolved);
        final Map<String, Object> worldValues = resolvedWorlds.get(worldName);
        if (worldValues != null) {
            values.putAll(worldValues);
        }
        values.putAll(temporary);
        final WorldSettings settings = new WorldSettings();
        final List<String> warnings = new ArrayList<>();
        SettingsRegistry.apply(settings, false, values, warnings);
        values.forEach((key, value) -> {
            if (key.startsWith("gamerules.")) {
                settings.gamerules.put(key.substring("gamerules.".length()), value);
            }
        });
        settings.rebuild(warnings);
        com.dreamserver.storage.RegionStorage.loadWorld(level);
        if (!settings.disabledStructureIds.isEmpty()) {
            final var structures = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
            for (final net.minecraft.resources.Identifier id : settings.disabledStructureIds) {
                if (structures.get(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.STRUCTURE, id)).isEmpty()) {
                    warnings.add("world.disabled-structures: unknown structure " + id);
                }
            }
        }
        level.dreamSettings = settings;
        ConfigBridge.apply(level.paperConfig(), ConfigBridge.WORLD_PREFIX, values, warnings); // paper-world.*
        if (!globalBridgeApplied) {
            globalBridgeApplied = true;
            final Object paperGlobal = io.papermc.paper.configuration.GlobalConfiguration.get();
            if (paperGlobal != null) {
                ConfigBridge.apply(paperGlobal, ConfigBridge.GLOBAL_PREFIX, resolved, warnings); // paper-global.*
            }
        }
        for (final String warning : warnings) {
            warnOnce("[" + worldName + "] " + warning);
        }
    }

    /** Applies gamerules from the template to a loaded world (needs the Bukkit world). */
    @SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
    public static void applyGamerules(final ServerLevel level) {
        final World world = level.getWorld();
        level.dreamSettings.gamerules.forEach((name, value) -> {
            final GameRule rule = GameRule.getByName(name);
            if (rule == null) {
                warnOnce("gamerules." + name + ": unknown gamerule");
                return;
            }
            try {
                final Object typed = rule.getType() == Boolean.class ? SettingsRegistry.coerce(boolean.class, value) : SettingsRegistry.coerce(int.class, value);
                world.setGameRule(rule, typed);
            } catch (final Exception ex) {
                warnOnce("gamerules." + name + ": invalid value '" + value + "'");
            }
        });
    }

    /** Called at the start of every world tick. */
    public static void tickWorld(final ServerLevel level) {
        com.dreamserver.storage.RegionStorage.maybeAutoTrain(level.getServer());
        final WorldSettings settings = level.dreamSettings;
        if (!settings.runtimeApplied) {
            settings.runtimeApplied = true;
            WorldRuntime.apply(level, level.getWorld());
        }
        WorldRuntime.tick(level);
    }

    private static synchronized void warnOnce(final String warning) {
        if (!WARNINGS.contains(warning)) {
            WARNINGS.add(warning);
            LOGGER.warn("[templates] {}", warning);
        }
    }

    /** Reloads dream.yml and templates, then re-applies every loaded world. */
    public static void reload(final MinecraftServer server) {
        problem = null;
        try {
            DreamConfig.load();
        } catch (final IllegalStateException ex) { // everything stays as it was
            problem = ex.getMessage();
            LOGGER.error("Nothing was reloaded. {}", ex.getMessage());
            return;
        }
        for (final ServerLevel level : server.getAllLevels()) {
            applyWorld(level);
            applyGamerules(level);
            level.dreamRefreshAllBlockEntityTickers();
        }
    }

    private static @org.jspecify.annotations.Nullable String problem;

    /** Why the last reload did nothing, or null. */
    public static @org.jspecify.annotations.Nullable String problem() {
        return problem;
    }

    /** Replaces the temporary values and applies them now (server thread). */
    public static void temporary(final MinecraftServer server, final Map<String, Object> values) {
        if (values.equals(temporary)) return;
        temporary = Map.copyOf(values);
        reload(server);
    }

    public static Map<String, Object> temporary() {
        return temporary;
    }

    public static void logSummary() {
        LOGGER.info("Template: {} ({})", activeTemplate, String.join(" -> ", chain));
        final List<String> changed = new ArrayList<>();
        for (final Map.Entry<String, Object> entry : resolved.entrySet()) {
            final SettingsRegistry.Entry meta = SettingsRegistry.entries().get(entry.getKey());
            if (meta == null) {
                if (SettingsRegistry.isKnown(entry.getKey())) changed.add(entry.getKey() + "=" + entry.getValue());
                continue;
            }
            final Object def = meta.defaultValue();
            final Object value = SettingsRegistry.coerce(meta.field().getType(), entry.getValue());
            if (!value.equals(def)) {
                changed.add(entry.getKey() + "=" + value);
            }
        }
        if (changed.isEmpty()) {
            LOGGER.info("Template changes nothing from vanilla behaviour.");
        } else {
            LOGGER.info("Template changes {} setting(s) from vanilla: {}", changed.size(), String.join(", ", changed));
        }
        if (!resolvedWorlds.isEmpty()) {
            LOGGER.info("Per-world overrides for: {}", String.join(", ", resolvedWorlds.keySet()));
        }
        for (final String warning : WARNINGS) {
            LOGGER.warn("[templates] {}", warning);
        }
    }

    public static String activeTemplate() {
        return activeTemplate;
    }

    public static List<String> chain() {
        return chain;
    }

    public static Map<String, Template> templates() {
        return TEMPLATES;
    }

    public static Map<String, Object> resolved() {
        return resolved;
    }

    public static Map<String, Map<String, Object>> resolvedWorlds() {
        return resolvedWorlds;
    }

    public static List<String> warnings() {
        return WARNINGS;
    }
}
