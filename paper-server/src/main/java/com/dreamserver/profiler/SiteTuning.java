package com.dreamserver.profiler;

import com.dreamserver.template.ConfigBridge;
import com.dreamserver.template.SettingsRegistry;
import com.dreamserver.template.TemplateManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Performance settings the viewer may change (profiler.web.edit, off by default). Only the settings listed here can be
 * changed, only to valid values, and every change can be undone. Values go to {@code overrides} in dream.yml.
 * Nothing here touches storage, the viewer itself or anything that needs a restart. Server thread only.
 */
final class SiteTuning {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    private static final Path LOG = DreamProfiler.FOLDER.resolve("tuning.json");
    private static final File CONFIG = new File(System.getProperty("dreamserver.config", "dream.yml"));
    private static final int KEEP = 100;

    /** {@code players}: players can notice the difference. {@code options} lists the choices of a text setting. */
    private record Item(String key, String type, double min, double max, List<String> options, boolean players) {
    }

    private static final Map<String, Item> ITEMS = new LinkedHashMap<>();

    private static void flag(final String key, final boolean players) {
        ITEMS.put(key, new Item(key, "bool", 0, 0, List.of(), players));
    }

    private static void number(final String key, final double min, final double max, final boolean players) {
        ITEMS.put(key, new Item(key, "int", min, max, List.of(), players));
    }

    static {
        flag("ai.dab.enabled", false);
        number("ai.dab.start-distance", 4, 128, false);
        number("ai.dab.max-tick-interval", 1, 100, false);
        number("world.simulation-distance", 2, 32, true);
        number("world.view-distance", 2, 32, true);
        number("entities.limits.items-per-chunk", -1, 10000, true);
        number("entities.limits.xp-orbs-per-chunk", -1, 10000, true);
        number("entities.limits.mobs-per-chunk", -1, 10000, true);
        number("world.spawn-limits.monsters", -1, 500, true);
        number("world.spawn-limits.animals", -1, 500, true);
        number("world.spawn-limits.water-animals", -1, 500, true);
        number("world.spawn-limits.water-ambient", -1, 500, true);
        number("world.spawn-limits.ambient", -1, 500, true);
        number("world.ticks-per-spawn.monsters", -1, 1200, true);
        flag("entities.push", true);
        flag("entities.ai.villagers", true);
        flag("block-entities.hoppers", true);
        flag("block-entities.furnaces", true);
        flag("block-entities.spawners", true);
        number("paper-world.collisions.max-entity-collisions", 0, 8, false);
        ITEMS.put("paper-world.misc.redstone-implementation", new Item("paper-world.misc.redstone-implementation", "choice", 0, 0, List.of("VANILLA", "EIGENCRAFT", "ALTERNATE_CURRENT"), false));
        flag("paper-world.misc.update-pathfinding-on-block-update", false);
        flag("paper-world.hopper.cooldown-when-full", false);
        flag("paper-world.hopper.disable-move-event", false);
        flag("paper-world.hopper.ignore-occluding-blocks", false);
        flag("paper-world.entities.armor-stands.tick", true);
        flag("paper-world.entities.armor-stands.do-collision-entity-lookups", true);
        flag("paper-world.environment.optimize-explosions", false);
        number("paper-world.tick-rates.mob-spawner", 1, 20, false);
        number("paper-world.tick-rates.grass-spread", 1, 40, false);
        number("paper-world.tick-rates.container-update", 1, 20, false);
        number("paper-world.chunks.max-auto-save-chunks-per-tick", 1, 64, false);
    }

    private SiteTuning() {
    }

    /** A change the server refused; the message goes to the page. */
    static final class Refused extends Exception {
        Refused(final String message) {
            super(message);
        }
    }

    private static @Nullable Object current(final String key) {
        if (key.startsWith(ConfigBridge.WORLD_PREFIX)) {
            final ServerLevel level = MinecraftServer.getServer().overworld();
            return ConfigBridge.read(level.paperConfig(), key.substring(ConfigBridge.WORLD_PREFIX.length()));
        }
        final Object value = TemplateManager.resolved().get(key);
        if (value != null) return value;
        final SettingsRegistry.Entry entry = SettingsRegistry.entries().get(key);
        return entry == null ? null : entry.defaultValue();
    }

    static JsonObject describe() {
        final JsonObject out = new JsonObject();
        final JsonArray items = new JsonArray();
        final YamlConfiguration config = YamlConfiguration.loadConfiguration(CONFIG);
        for (final Item item : ITEMS.values()) {
            final Object value = current(item.key);
            if (value == null) continue; // not in this version of Paper
            final JsonObject json = new JsonObject();
            json.addProperty("key", item.key);
            json.addProperty("type", item.type);
            json.addProperty("value", String.valueOf(value));
            json.addProperty("overridden", config.isSet("overrides." + item.key));
            json.addProperty("players", item.players);
            if (TemplateManager.temporary().containsKey(item.key)) json.addProperty("temporary", true);
            if (item.type.equals("int")) {
                json.addProperty("min", item.min);
                json.addProperty("max", item.max);
            }
            if (!item.options.isEmpty()) {
                final JsonArray options = new JsonArray();
                item.options.forEach(options::add);
                json.add("options", options);
            }
            items.add(json);
        }
        out.add("items", items);
        out.addProperty("serverViewDistance", MinecraftServer.getServer().overworld().getWorld().getViewDistance());
        out.addProperty("serverSimulationDistance", MinecraftServer.getServer().overworld().getWorld().getSimulationDistance());
        out.add("changes", log());
        return out;
    }

    private static Object parse(final Item item, final String text) throws Refused {
        switch (item.type) {
            case "bool" -> {
                if (text.equals("true")) return true;
                if (text.equals("false")) return false;
            }
            case "int" -> {
                try {
                    final int value = Integer.parseInt(text);
                    if (value >= item.min && value <= item.max) return value;
                } catch (final NumberFormatException ignored) {
                }
                throw new Refused(item.key + ": use um número de " + (int) item.min + " a " + (int) item.max);
            }
            default -> {
                if (item.options.contains(text)) return text;
            }
        }
        throw new Refused(item.key + ": valor inválido");
    }

    /** The parsed value of a setting that a profile or a test may use. */
    static Object check(final String key, final String text) throws Refused {
        final Item item = ITEMS.get(key);
        if (item == null || current(key) == null) throw new Refused(key + " não pode ser mudado pelo site");
        return parse(item, text);
    }

    static String shown(final String key) {
        return String.valueOf(current(key));
    }

    private static void notTemporary(final String key) throws Refused {
        if (TemplateManager.temporary().containsKey(key)) throw new Refused(key + " está sendo controlado por um perfil de horário ou por um teste. Pare-o primeiro");
    }

    /** Sets a value (null = back to what the template says) and returns the entry of the change log. */
    static JsonObject set(final String key, final @Nullable String text) throws Refused, IOException {
        final Item item = ITEMS.get(key);
        if (item == null || current(key) == null) throw new Refused(key + " não pode ser mudado pelo site");
        notTemporary(key);
        final Object value = text == null ? null : parse(item, text);
        final YamlConfiguration config = com.dreamserver.template.SettingsFile.read(CONFIG);
        final String path = "overrides." + key;
        final Object before = config.get(path);
        final String shownBefore = String.valueOf(current(key));
        write(config, path, value);
        final String shownAfter = String.valueOf(current(key));
        if (value != null && !shownAfter.equalsIgnoreCase(String.valueOf(value))) { // refused by Paper, or fixed by a -Ddreamserver property
            write(com.dreamserver.template.SettingsFile.read(CONFIG), path, before);
            throw new Refused(key + ": o servidor não aceitou " + value + " (continua " + shownAfter + ")");
        }
        final JsonObject entry = new JsonObject();
        entry.addProperty("id", Long.toString(System.currentTimeMillis(), 36));
        entry.addProperty("t", System.currentTimeMillis());
        entry.addProperty("key", key);
        entry.addProperty("from", shownBefore);
        entry.addProperty("to", shownAfter);
        // what dream.yml said, to put it back exactly
        if (before != null) entry.addProperty("raw", String.valueOf(before));
        if (value != null) entry.addProperty("set", String.valueOf(value));
        final JsonArray log = log();
        log.add(entry);
        while (log.size() > KEEP) log.remove(0);
        save(log);
        LOGGER.info("Viewer changed {}: {} -> {}", key, shownBefore, shownAfter);
        return entry;
    }

    /** Puts back what dream.yml said before a change, unless somebody changed the same setting again. */
    static JsonObject undo(final String id) throws Refused, IOException {
        final JsonArray log = log();
        for (int i = log.size() - 1; i >= 0; i--) {
            final JsonObject entry = log.get(i).getAsJsonObject();
            if (!entry.get("id").getAsString().equals(id)) continue;
            if (entry.has("undone")) throw new Refused("Essa mudança já foi desfeita");
            final String key = entry.get("key").getAsString();
            final Item item = ITEMS.get(key);
            if (item == null) throw new Refused(key + " não pode ser mudado pelo site");
            notTemporary(key);
            final YamlConfiguration config = com.dreamserver.template.SettingsFile.read(CONFIG);
            final Object now = config.get("overrides." + key);
            final String expected = entry.has("set") ? entry.get("set").getAsString() : null;
            if (!java.util.Objects.equals(now == null ? null : String.valueOf(now), expected)) throw new Refused(key + " foi mudado de novo depois disso; desfaça a mudança mais recente primeiro");
            final Object raw = entry.has("raw") ? raw(item, entry.get("raw").getAsString()) : null;
            write(config, "overrides." + key, raw);
            entry.addProperty("undone", System.currentTimeMillis());
            save(log);
            LOGGER.info("Viewer undid the change of {}: now {}", key, current(key));
            return entry;
        }
        throw new Refused("Mudança não encontrada");
    }

    /** The old value was written by the owner: keep it even outside the limits of the page. */
    private static Object raw(final Item item, final String text) {
        try {
            if (item.type.equals("int")) return Integer.parseInt(text);
        } catch (final NumberFormatException ignored) {
        }
        return item.type.equals("bool") && (text.equals("true") || text.equals("false")) ? Boolean.parseBoolean(text) : text;
    }

    private static void write(final YamlConfiguration config, final String path, final @Nullable Object value) throws IOException {
        config.set(path, value);
        for (int dot = path.lastIndexOf('.'); value == null && dot > 0; dot = path.lastIndexOf('.', dot - 1)) { // leave no empty sections behind
            final String parent = path.substring(0, dot);
            if (parent.equals("overrides") || !config.isConfigurationSection(parent) || !config.getConfigurationSection(parent).getKeys(false).isEmpty()) break;
            config.set(parent, null);
        }
        config.save(CONFIG);
        TemplateManager.reload(MinecraftServer.getServer());
    }

    private static JsonArray log() {
        try {
            if (Files.isRegularFile(LOG)) {
                final JsonElement json = JsonParser.parseString(Files.readString(LOG, StandardCharsets.UTF_8));
                if (json.isJsonArray()) return json.getAsJsonArray();
            }
        } catch (final IOException | RuntimeException ex) {
            LOGGER.warn("Could not read {}", LOG, ex);
        }
        return new JsonArray();
    }

    private static void save(final JsonArray log) throws IOException {
        Files.createDirectories(LOG.getParent());
        final Path temp = LOG.resolveSibling("tuning.json.tmp");
        Files.writeString(temp, log.toString(), StandardCharsets.UTF_8);
        Files.move(temp, LOG, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
