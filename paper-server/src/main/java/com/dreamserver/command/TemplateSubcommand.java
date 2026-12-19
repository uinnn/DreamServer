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
import com.dreamserver.ui.Card;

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
                if (failed(sender)) return;
                Card.line(sender, Card.TEMPLATE, "item/book", "Reloaded. Active template: " + TemplateManager.activeTemplate()
                    + (TemplateManager.warnings().isEmpty() ? "" : " (" + TemplateManager.warnings().size() + " warning(s) in console)"));
            }
            case "settings" -> settings(sender, args.length > 2 ? args[2] : "");
            case "world" -> world(sender, args);
            case "set" -> set(sender, args, false);
            case "unset" -> set(sender, args, true);
            case "create" -> create(sender, args);
            case "diff" -> diff(sender, args);
            default -> Card.error(sender, "Usage: /dream template <" + String.join("|", ACTIONS) + ">");
        }
    }

    private static void list(final CommandSender sender) {
        final Card card = Card.of(Card.TEMPLATE, "item/book", "Templates", TemplateManager.templates().size() + " in " + TemplateManager.DIRECTORY);
        card.section("Active").statRaw("Template", Card.color(Card.TEMPLATE, TemplateManager.activeTemplate()) + " " + Card.color(Card.DIM, String.join(" ➞ ", TemplateManager.chain())));
        card.section("Available");
        for (final Template template : TemplateManager.templates().values()) {
            final boolean active = template.id().equals(TemplateManager.activeTemplate());
            card.raw("<hover:show_text:'<" + Card.VALUE + ">" + Card.esc(template.description()).replace("'", "\\'") + "<newline><" + Card.DIM + ">Click to use it'>"
                + "<click:run_command:'/dream template use " + template.id() + "'>"
                + (active ? Card.color(Card.TEMPLATE, "● " + template.id()) : Card.color(Card.WHITE, template.id()))
                + (template.parents().isEmpty() ? "" : " " + Card.color(Card.DIM, "extends " + String.join(", ", template.parents()))) + "</click>");
        }
        card.note("Hover for the description, click to switch.");
        card.controls(
            "/dream template info <name>", "What a template changes", "/dream template info ",
            "/dream template diff <a> <b>", "Compare two templates", "/dream template diff ",
            "/dream template create <name>", "New template file", "/dream template create ");
        card.send(sender);
    }

    private static void info(final CommandSender sender, final String id) {
        final Template template = TemplateManager.templates().get(id);
        if (template == null) {
            Card.error(sender, "Unknown template " + id + ". Use /dream template list");
            return;
        }
        final boolean active = id.equals(TemplateManager.activeTemplate());
        final Card card = Card.of(Card.TEMPLATE, "item/book", template.name(), active ? "active template" : "template");
        card.description(template.description());
        card.section("Inheritance").stat("Chain", active ? String.join(" ➞ ", TemplateManager.chain()) : (template.parents().isEmpty() ? "-" : "extends " + String.join(", ", template.parents())));
        card.section(active ? "Effective settings" : "Settings in this file");
        print(card, active ? TemplateManager.resolved() : template.settings());
        template.worlds().forEach((world, values) -> {
            card.section("World " + world);
            print(card, values);
        });
        if (!active) card.action("Click to use this template", "/dream template use " + id, "Switches the server to " + id + " and reloads");
        card.send(sender);
    }

    private static void print(final Card card, final Map<String, Object> values) {
        if (values.isEmpty()) {
            card.bullet("nothing - vanilla behaviour");
            return;
        }
        final Map<String, String> lines = new java.util.TreeMap<>();
        values.forEach((key, value) -> lines.put(key, value(value)));
        grouped(card, lines, "");
    }

    /** Config keys grouped by category: the category becomes a section header, keys stay in plain text. */
    private static void grouped(final Card card, final Map<String, String> keyToValue, final String headerPrefix) {
        String group = null;
        for (final Map.Entry<String, String> e : new java.util.TreeMap<>(keyToValue).entrySet()) {
            final String key = e.getKey();
            final int split = key.startsWith("paper-") ? key.indexOf('.', key.indexOf('.') + 1) : key.indexOf('.');
            final String category = split < 0 ? "other" : key.substring(0, split);
            final String rest = split < 0 ? key : key.substring(split + 1);
            if (!category.equals(group)) {
                group = category;
                card.section(headerPrefix + category);
            }
            card.raw("<" + Card.WHITE + ">" + Card.esc(rest) + "<" + Card.DIM + ">: " + e.getValue());
        }
    }

    private static String value(final Object value) {
        final String text = String.valueOf(value);
        if (text.equals("true")) return Card.color(Card.GOOD, "true");
        if (text.equals("false")) return Card.color(Card.BAD, "false");
        return Card.color(Card.VALUE, text);
    }

    private static void use(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            Card.error(sender, "Usage: /dream template use <name>");
            return;
        }
        if (!TemplateManager.templates().containsKey(args[2])) {
            Card.error(sender, "Unknown template " + args[2] + ". /dream template list");
            return;
        }
        try {
            DreamConfig.setTemplate(args[2]);
        } catch (final Exception ex) {
            Card.error(sender, "Could not write dream.yml: " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        Card.line(sender, Card.TEMPLATE, "item/book", "Active template: " + TemplateManager.activeTemplate()
            + ". Settings marked (restart) in /dream template settings take full effect after a restart.");
    }

    /** Tells why nothing was reloaded. */
    private static boolean failed(final CommandSender sender) {
        if (TemplateManager.problem() == null) return false;
        Card.error(sender, "Nothing was reloaded. " + TemplateManager.problem());
        return true;
    }

    private static void settings(final CommandSender sender, final String filter) {
        final Card card = Card.of(Card.TEMPLATE, "item/comparator", "Settings", filter.isEmpty() ? "every template key" : "matching " + filter);
        String group = "";
        int shown = 0;
        for (final SettingsRegistry.Entry entry : SettingsRegistry.entries().values()) {
            if (!filter.isEmpty() && !entry.key().contains(filter)) continue;
            final String section = entry.key().substring(0, entry.key().indexOf('.'));
            if (!section.equals(group)) {
                group = section;
                card.section(section);
            }
            final Object def = entry.defaultValue();
            final Object effective = TemplateManager.resolved().containsKey(entry.key()) ? TemplateManager.resolved().get(entry.key()) : def;
            final boolean changed = !String.valueOf(effective).equals(String.valueOf(def));
            card.raw("<hover:show_text:'<" + Card.WHITE + ">" + Card.esc(entry.key()) + "<newline><" + Card.VALUE + ">" + Card.esc(entry.meta().description()).replace("'", "\\'")
                + "<newline><" + Card.DIM + ">Default: " + Card.esc(String.valueOf(def)) + (entry.meta().restart() ? " • needs restart" : "") + (entry.global() ? " • server-wide" : " • per world")
                + "<newline><" + Card.DIM + ">Click to set it'><click:suggest_command:'/dream template set " + entry.key() + " '>"
                + "<" + Card.WHITE + ">" + Card.esc(entry.key().substring(entry.key().indexOf('.') + 1)) + "<" + Card.DIM + ">: " + value(effective)
                + (changed ? " " + Card.color(Card.DIM, "(changed)") : "") + "</click>");
            shown++;
        }
        if (shown == 0) card.bullet("no setting matches " + filter);
        card.note("Hover a key for its description, click to set it.");
        card.note("Also: gamerules.<name>, paper-world.<path>, paper-global.<path>");
        card.send(sender);
    }

    private static void world(final CommandSender sender, final String[] args) {
        World world = args.length > 2 ? Bukkit.getWorld(args[2]) : sender instanceof Player player ? player.getWorld() : Bukkit.getWorlds().get(0);
        if (world == null) {
            Card.error(sender, "Unknown world.");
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
        final Card card = Card.of(Card.TEMPLATE, "item/filled_map", world.getName(),
            changed.isEmpty() ? "vanilla behaviour" : changed.size() + " changes from vanilla");
        if (changed.isEmpty()) {
            card.section("Settings").bullet("nothing is changed in this world");
        }
        final Map<String, String> lines = new java.util.TreeMap<>();
        for (final String line : changed) {
            final int eq = line.indexOf(" = ");
            lines.put(line.substring(0, eq), value(line.substring(eq + 3)));
        }
        grouped(card, lines, "");
        card.send(sender);
    }

    private static void set(final CommandSender sender, final String[] args, final boolean unset) {
        if (args.length < (unset ? 3 : 4)) {
            Card.error(sender, "Usage: /dream template " + (unset ? "unset <key> [world]" : "set <key> <value> [world]"));
            return;
        }
        final String key = args[2];
        if (!SettingsRegistry.isKnown(key)) {
            Card.error(sender, "Unknown setting " + key + ". /dream template settings");
            return;
        }
        final String world = unset ? (args.length > 3 ? args[3] : null) : (args.length > 4 ? args[4] : null);
        final File file = new File(System.getProperty("dreamserver.config", "dream.yml"));
        final YamlConfiguration config;
        try {
            config = com.dreamserver.template.SettingsFile.read(file);
        } catch (final java.io.IOException ex) {
            Card.error(sender, ex.getMessage());
            return;
        }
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
            Card.error(sender, "Could not write dream.yml: " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        if (failed(sender)) return;
        Card.line(sender, Card.TEMPLATE, "item/comparator", (unset ? "Removed " : "Set ") + path + (unset ? "" : " = " + args[3]) + " (dream.yml) and reloaded.");
    }

    private static void create(final CommandSender sender, final String[] args) {
        if (args.length < 3 || !args[2].matches("[a-z0-9_-]+")) {
            Card.error(sender, "Usage: /dream template create <name: a-z 0-9 _ -> [extends]");
            return;
        }
        final File file = new File(TemplateManager.DIRECTORY, args[2] + ".yml");
        if (file.exists()) {
            Card.error(sender, "Template " + args[2] + " already exists: " + file);
            return;
        }
        final String parent = args.length > 3 ? args[3] : TemplateManager.activeTemplate();
        if (!TemplateManager.templates().containsKey(parent)) {
            Card.error(sender, "Unknown template " + parent + " to extend.");
            return;
        }
        try {
            java.nio.file.Files.writeString(file.toPath(), "name: " + args[2] + "\ndescription: \"\"\nextends: " + parent + "\nsettings: {}\n"
                + "# Add settings here, e.g.\n# settings:\n#   block-ticks:\n#     crop-growth: false\n# See /dream template settings for every key.\n");
        } catch (final java.io.IOException ex) {
            Card.error(sender, "Could not create " + file + ": " + ex.getMessage());
            return;
        }
        TemplateManager.reload(MinecraftServer.getServer());
        Card.of(Card.TEMPLATE, "item/writable_book", "Template created", args[2])
            .section("File").stat("Path", file.getPath(), Card.WHITE).stat("Extends", parent)
            .note("Edit the file, then use it.")
            .action("Click to use " + args[2], "/dream template use " + args[2], "Switches the server to " + args[2])
            .send(sender);
    }

    private static void diff(final CommandSender sender, final String[] args) {
        if (args.length < 4) {
            Card.error(sender, "Usage: /dream template diff <a> <b>");
            return;
        }
        final Map<String, Object> a = flattened(args[2]);
        final Map<String, Object> b = flattened(args[3]);
        if (a == null || b == null) {
            Card.error(sender, "Unknown template. /dream template list");
            return;
        }
        final java.util.TreeSet<String> keys = new java.util.TreeSet<>(a.keySet());
        keys.addAll(b.keySet());
        final Card card = Card.of(Card.TEMPLATE, "item/comparator", args[2] + " ➞ " + args[3], "template diff");
        final Map<String, String> lines = new java.util.TreeMap<>();
        int differences = 0;
        for (final String key : keys) {
            final Object va = a.containsKey(key) ? a.get(key) : defaultOf(key);
            final Object vb = b.containsKey(key) ? b.get(key) : defaultOf(key);
            if (!String.valueOf(va).equals(String.valueOf(vb))) {
                lines.put(key, value(va) + " <" + Card.DIM + ">➞ " + value(vb));
                differences++;
            }
        }
        grouped(card, lines, "");
        if (differences == 0) card.section("Differences").bullet("the two templates behave the same");
        card.note("Template files only, without dream.yml overrides.");
        card.send(sender);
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
