package com.dreamserver.command;

import com.dreamserver.config.DreamConfig;
import com.dreamserver.template.SettingsRegistry;
import com.dreamserver.template.Template;
import com.dreamserver.template.TemplateManager;
import com.dreamserver.template.WorldSettings;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

/** /dream template list|info|use|reload|settings|world|set|unset */
final class TemplateSubcommand {

    static final List<String> ACTIONS = List.of("list", "info", "use", "reload", "settings", "world", "set", "unset", "create", "diff");

    private TemplateSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        switch (action) {
            case "list" -> list(sender);
            case "info" -> info(sender, args.length > 2 ? args[2] : TemplateManager.activeTemplate());
            case "use" -> use(sender, args);
            case "reload" -> {
                TemplateManager.reload(MinecraftServer.getServer());
                sender.sendMessage("Reloaded dream.yml and templates. Active: " + TemplateManager.activeTemplate()
                    + (TemplateManager.warnings().isEmpty() ? "" : " (" + TemplateManager.warnings().size() + " warning(s), see console)"));
            }
            case "settings" -> settings(sender, args.length > 2 ? args[2] : "");
            case "world" -> world(sender, args);
            case "set" -> set(sender, args, false);
            case "unset" -> set(sender, args, true);
            case "create" -> create(sender, args);
            case "diff" -> diff(sender, args);
            default -> sender.sendMessage("Usage: /dream template <" + String.join("|", ACTIONS) + ">");
        }
    }

    private static void list(final CommandSender sender) {
        sender.sendMessage("Templates in " + TemplateManager.DIRECTORY + " (active: " + TemplateManager.activeTemplate() + "):");
        for (final Template template : TemplateManager.templates().values()) {
            sender.sendMessage((template.id().equals(TemplateManager.activeTemplate()) ? " * " : " - ") + template.id()
                + (template.parents().isEmpty() ? "" : " extends " + String.join(", ", template.parents()))
                + " : " + template.description());
        }
    }

    private static void info(final CommandSender sender, final String id) {
        final Template template = TemplateManager.templates().get(id);
        if (template == null) {
            sender.sendMessage("Unknown template " + id + ". /dream template list");
            return;
        }
        sender.sendMessage(template.name() + " (" + template.id() + ") - " + template.description());
        if (!template.parents().isEmpty()) {
            sender.sendMessage(" extends: " + String.join(", ", template.parents()));
        }
        if (id.equals(TemplateManager.activeTemplate())) {
            sender.sendMessage(" resolved chain: " + String.join(" -> ", TemplateManager.chain()));
            sender.sendMessage(" effective settings (template + dream.yml overrides):");
            print(sender, TemplateManager.resolved());
        } else {
            sender.sendMessage(" settings declared in this file:");
            print(sender, template.settings());
        }
        template.worlds().forEach((world, values) -> {
            sender.sendMessage(" world " + world + ":");
            print(sender, values);
        });
    }

    private static void print(final CommandSender sender, final Map<String, Object> values) {
        if (values.isEmpty()) {
            sender.sendMessage("   (nothing - vanilla behaviour)");
        }
        values.forEach((key, value) -> sender.sendMessage("   " + key + ": " + value));
    }

    private static void use(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            sender.sendMessage("Usage: /dream template use <name>");
            return;
        }
        if (!TemplateManager.templates().containsKey(args[2])) {
            sender.sendMessage("Unknown template " + args[2] + ". /dream template list");
            return;
        }
        try {
            DreamConfig.setTemplate(args[2]);
        } catch (final Exception ex) {
            sender.sendMessage("Could not write dream.yml: " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        sender.sendMessage("Active template: " + TemplateManager.activeTemplate()
            + ". Settings marked (restart) in /dream template settings take full effect after a restart.");
    }

    private static void settings(final CommandSender sender, final String filter) {
        sender.sendMessage("Settings" + (filter.isEmpty() ? "" : " matching '" + filter + "'") + " (key = effective value [default]):");
        for (final SettingsRegistry.Entry entry : SettingsRegistry.entries().values()) {
            if (!filter.isEmpty() && !entry.key().contains(filter)) {
                continue;
            }
            final Object effective = TemplateManager.resolved().containsKey(entry.key()) ? TemplateManager.resolved().get(entry.key()) : entry.defaultValue();
            sender.sendMessage(" " + entry.key() + " = " + effective + " [" + entry.defaultValue() + "]"
                + (entry.global() ? " (server)" : "") + (entry.meta().restart() ? " (restart)" : "") + " - " + entry.meta().description());
        }
        sender.sendMessage(" gamerules.<name> = <value> applies any gamerule per world.");
    }

    private static void world(final CommandSender sender, final String[] args) {
        World world = args.length > 2 ? Bukkit.getWorld(args[2]) : sender instanceof Player player ? player.getWorld() : Bukkit.getWorlds().get(0);
        if (world == null) {
            sender.sendMessage("Unknown world.");
            return;
        }
        final ServerLevel level = ((CraftWorld) world).getHandle();
        final WorldSettings defaults = new WorldSettings();
        final List<String> changed = new ArrayList<>();
        for (final SettingsRegistry.Entry entry : SettingsRegistry.entries().values()) {
            if (entry.global()) {
                continue;
            }
            try {
                final Object value = entry.field().get(level.dreamSettings);
                if (!value.equals(entry.field().get(defaults))) {
                    changed.add(entry.key() + " = " + value);
                }
            } catch (final ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        level.dreamSettings.gamerules.forEach((rule, value) -> changed.add("gamerules." + rule + " = " + value));
        final Map<String, Object> effective = new java.util.LinkedHashMap<>(TemplateManager.resolved());
        final Map<String, Object> perWorld = TemplateManager.resolvedWorlds().get(world.getName());
        if (perWorld != null) effective.putAll(perWorld);
        effective.forEach((key, value) -> {
            if (key.startsWith(com.dreamserver.template.ConfigBridge.WORLD_PREFIX) || key.startsWith(com.dreamserver.template.ConfigBridge.GLOBAL_PREFIX)) changed.add(key + " = " + value);
        });
        sender.sendMessage("World " + world.getName() + ": " + (changed.isEmpty() ? "vanilla behaviour" : changed.size() + " change(s)"));
        changed.forEach(line -> sender.sendMessage(" " + line));
    }

    private static void set(final CommandSender sender, final String[] args, final boolean unset) {
        if (args.length < (unset ? 3 : 4)) {
            sender.sendMessage("Usage: /dream template " + (unset ? "unset <key> [world]" : "set <key> <value> [world]"));
            return;
        }
        final String key = args[2];
        if (!SettingsRegistry.isKnown(key)) {
            sender.sendMessage("Unknown setting " + key + ". /dream template settings");
            return;
        }
        final String world = unset ? (args.length > 3 ? args[3] : null) : (args.length > 4 ? args[4] : null);
        final File file = new File(System.getProperty("dreamserver.config", "dream.yml"));
        final YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
        final String path = (world == null ? "overrides." : "worlds." + world + ".") + key;
        if (unset) {
            config.set(path, null);
        } else {
            final SettingsRegistry.Entry entry = SettingsRegistry.entries().get(key);
            Object value = args[3];
            if (entry != null && entry.field().getType() == List.class) {
                value = args[3].isEmpty() ? List.of() : List.of(args[3].split(","));
            } else if (args[3].equalsIgnoreCase("true") || args[3].equalsIgnoreCase("false")) {
                value = Boolean.parseBoolean(args[3]);
            } else if (args[3].matches("-?\\d+")) {
                value = Integer.parseInt(args[3]);
            }
            config.set(path, value);
        }
        try {
            config.save(file);
        } catch (final Exception ex) {
            sender.sendMessage("Could not write dream.yml: " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        sender.sendMessage((unset ? "Removed " : "Set ") + path + (unset ? "" : " = " + args[3]) + " in dream.yml and reloaded.");
    }

    private static void create(final CommandSender sender, final String[] args) {
        if (args.length < 3 || !args[2].matches("[a-z0-9_-]+")) {
            sender.sendMessage("Usage: /dream template create <name: a-z 0-9 _ -> [extends]");
            return;
        }
        final File file = new File(TemplateManager.DIRECTORY, args[2] + ".yml");
        if (file.exists()) {
            sender.sendMessage("Template " + args[2] + " already exists: " + file);
            return;
        }
        final String parent = args.length > 3 ? args[3] : TemplateManager.activeTemplate();
        if (!TemplateManager.templates().containsKey(parent)) {
            sender.sendMessage("Unknown template " + parent + " to extend.");
            return;
        }
        try {
            java.nio.file.Files.writeString(file.toPath(), "name: " + args[2] + "\ndescription: \"\"\nextends: " + parent + "\nsettings: {}\n"
                + "# Add settings here, e.g.\n# settings:\n#   block-ticks:\n#     crop-growth: false\n# See /dream template settings for every key.\n");
        } catch (final java.io.IOException ex) {
            sender.sendMessage("Could not create " + file + ": " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        sender.sendMessage("Created " + file + " extending " + parent + ". Edit it, then /dream template use " + args[2]);
    }

    private static void diff(final CommandSender sender, final String[] args) {
        if (args.length < 4) {
            sender.sendMessage("Usage: /dream template diff <a> <b>");
            return;
        }
        final Map<String, Object> a = flattened(args[2]);
        final Map<String, Object> b = flattened(args[3]);
        if (a == null || b == null) {
            sender.sendMessage("Unknown template. /dream template list");
            return;
        }
        final java.util.TreeSet<String> keys = new java.util.TreeSet<>(a.keySet());
        keys.addAll(b.keySet());
        int differences = 0;
        for (final String key : keys) {
            final Object va = a.containsKey(key) ? a.get(key) : defaultOf(key);
            final Object vb = b.containsKey(key) ? b.get(key) : defaultOf(key);
            if (!String.valueOf(va).equals(String.valueOf(vb))) {
                sender.sendMessage(" " + key + ": " + va + " -> " + vb);
                differences++;
            }
        }
        sender.sendMessage(differences + " difference(s) between " + args[2] + " and " + args[3] + " (template files only, without dream.yml overrides).");
    }

    private static Object defaultOf(final String key) {
        final SettingsRegistry.Entry entry = SettingsRegistry.entries().get(key);
        return entry == null ? "(unset)" : entry.defaultValue();
    }

    /** Settings of a template with its parents applied (no dream.yml overrides). */
    private static Map<String, Object> flattened(final String id) {
        if (!TemplateManager.templates().containsKey(id)) {
            return null;
        }
        final Map<String, Object> out = new java.util.LinkedHashMap<>();
        collect(id, out, new java.util.HashSet<>());
        return out;
    }

    private static void collect(final String id, final Map<String, Object> out, final java.util.Set<String> seen) {
        final Template template = TemplateManager.templates().get(id);
        if (template == null || !seen.add(id)) {
            return;
        }
        for (final String parent : template.parents()) {
            collect(parent, out, seen);
        }
        out.putAll(template.settings());
    }

    static List<String> complete(final String[] args) {
        if (args.length == 2) {
            return ACTIONS.stream().filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 3) {
            return switch (args[1].toLowerCase(Locale.ROOT)) {
                case "use", "info", "diff" -> TemplateManager.templates().keySet().stream().filter(s -> s.startsWith(args[2])).toList();
                case "set", "unset", "settings" -> SettingsRegistry.entries().keySet().stream().filter(s -> s.startsWith(args[2])).toList();
                case "world" -> Bukkit.getWorlds().stream().map(World::getName).toList();
                default -> List.of();
            };
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("set")) {
            return List.of("true", "false");
        }
        return List.of();
    }
}
