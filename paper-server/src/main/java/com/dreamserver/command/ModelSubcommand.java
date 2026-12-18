package com.dreamserver.command;

import com.dreamserver.ui.Card;
import com.dreamserver.world.AreaModel;
import com.dreamserver.world.AreaOptions;
import com.dreamserver.world.Areas;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

/** /dream model: areas that go back to how they were saved. */
final class ModelSubcommand {

    private static final String SPRITE = "item/map";
    private static final List<String> ACTIONS = List.of("pos1", "pos2", "save", "reset", "place", "set", "info", "copy", "update", "list", "forget", "delete");

    private record Corner(World world, BlockPos pos) {
    }

    private static final Map<UUID, Corner[]> CORNERS = new HashMap<>();

    private ModelSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String name = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        switch (args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "") {
            case "pos1" -> corner(sender, 0);
            case "pos2" -> corner(sender, 1);
            case "save" -> save(sender, name, args);
            case "update" -> update(sender, name);
            case "reset" -> reset(sender, name, args);
            case "place" -> place(sender, name, args);
            case "list" -> list(sender);
            case "set" -> set(sender, name, args);
            case "info" -> info(sender, name);
            case "copy" -> copy(sender, name, args);
            case "forget" -> {
                if (Areas.forget(name)) Card.line(sender, Card.DREAM, SPRITE, "Area " + name + " forgotten. The blocks stay as they are.");
                else Card.error(sender, "There is no area called " + name + ".");
            }
            case "delete" -> delete(sender, name);
            default -> help(sender);
        }
    }

    private static void help(final CommandSender sender) {
        Card.of(Card.DREAM, SPRITE, "Models", "areas that go back")
            .description("Save an area once, then bring it back whenever you want.")
            .controls("/dream model pos1", "First corner, where you look", "/dream model pos1",
                "/dream model pos2", "The other corner", "/dream model pos2",
                "/dream model save <name>", "Save it (add: entities)", "/dream model save ",
                "/dream model reset <area>", "Bring it back (add: now, full)", "/dream model reset ",
                "/dream model place <model> <area>", "A copy where you stand", "/dream model place ",
                "/dream model set <area> <option>", "Reset by itself, mines, styles", "/dream model set ",
                "/dream model info <area>", "Options and how much is broken", "/dream model info ",
                "/dream model copy <model> <new> <change>", "Turned, mirrored, other blocks", "/dream model copy ",
                "/dream model update <area>", "Save it again as it is now", "/dream model update ",
                "/dream model list", "Areas and models", "/dream model list",
                "/dream model forget <area>", "Stop following an area", "/dream model forget ",
                "/dream model delete <model>", "Delete the saved file", "/dream model delete ")
            .send(sender);
    }

    private static String at(final BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static BlockPos pos(final Location l) {
        return new BlockPos(l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    private static void corner(final CommandSender sender, final int which) {
        if (!(sender instanceof final Player player)) {
            Card.error(sender, "From the console, write the corners: /dream model save <name> x1 y1 z1 x2 y2 z2 <world>");
            return;
        }
        final org.bukkit.block.Block target = player.getTargetBlockExact(100);
        final Corner[] corners = CORNERS.computeIfAbsent(player.getUniqueId(), k -> new Corner[2]);
        corners[which] = new Corner(player.getWorld(), pos(target == null ? player.getLocation() : target.getLocation()));
        String size = "";
        if (corners[0] != null && corners[1] != null && corners[0].world == corners[1].world) {
            final BlockPos a = BlockPos.min(corners[0].pos, corners[1].pos), b = BlockPos.max(corners[0].pos, corners[1].pos);
            size = " (" + (b.getX() - a.getX() + 1) + " x " + (b.getY() - a.getY() + 1) + " x " + (b.getZ() - a.getZ() + 1) + ")";
        }
        Card.line(sender, Card.DREAM, SPRITE, "Corner " + (which + 1) + ": " + at(corners[which].pos) + (target == null ? ", where you stand" : "") + size);
    }

    /** The numbers from {@code args[from]} on, or null when they are not numbers. */
    private static int @Nullable [] numbers(final String[] args, final int from, final int count) {
        if (args.length < from + count) return null;
        final int[] out = new int[count];
        try {
            for (int i = 0; i < count; i++) out[i] = Integer.parseInt(args[from + i]);
        } catch (final NumberFormatException ex) {
            return null;
        }
        return out;
    }

    private static @Nullable World world(final CommandSender sender, final String[] args, final int index) {
        final World named = args.length > index ? Bukkit.getWorld(args[index]) : null;
        return named != null ? named : sender instanceof final Player player ? player.getWorld() : null;
    }

    private static void save(final CommandSender sender, final String name, final String[] args) {
        if (!Areas.validName(name)) {
            Card.error(sender, "Usage: /dream model save <name> [entities]. Names use a-z, 0-9, _ and -.");
            return;
        }
        if (Areas.modelExists(name) || Areas.all().containsKey(name)) {
            Card.error(sender, name + " already exists. Use /dream model update " + name + " to save it again.");
            return;
        }
        final int[] c = numbers(args, 3, 6);
        final BlockPos from, to;
        final World world;
        if (c != null) {
            from = new BlockPos(c[0], c[1], c[2]);
            to = new BlockPos(c[3], c[4], c[5]);
            world = world(sender, args, 9);
        } else {
            final Corner[] corners = sender instanceof final Player player ? CORNERS.get(player.getUniqueId()) : null;
            if (corners == null || corners[0] == null || corners[1] == null || corners[0].world != corners[1].world) {
                Card.error(sender, "Choose both corners first, in the same world: /dream model pos1 and pos2.");
                return;
            }
            from = corners[0].pos;
            to = corners[1].pos;
            world = corners[0].world;
        }
        if (world == null) {
            Card.error(sender, "Unknown world.");
            return;
        }
        save(sender, name, ((CraftWorld) world).getHandle(), from, to, Arrays.asList(args).subList(3, args.length).contains("entities"));
    }

    private static void save(final CommandSender sender, final String name, final ServerLevel level, final BlockPos from, final BlockPos to, final boolean entities) {
        Card.line(sender, Card.DIM, "item/clock_00", "Saving " + name + "...");
        Areas.save(name, level, from, to, entities, true, (model, error) -> {
            if (model == null) {
                Card.error(sender, "Could not save " + name + ": " + error);
                return;
            }
            Card.of(Card.DREAM, SPRITE, name, "model saved").section("Information")
                .stat("Size", model.sizeX + " x " + model.sizeY + " x " + model.sizeZ)
                .stat("Blocks", String.format(Locale.ROOT, "%,d", model.volume()))
                .stat("File", Card.bytes(Areas.fileSize(name)))
                .stat("Entities", entities ? "included" : "not included")
                .action("Click to bring it back", "/dream model reset " + name, "Changes only what is different").send(sender);
        });
    }

    private static void update(final CommandSender sender, final String name) {
        final Areas.Area area = Areas.all().get(name);
        final ServerLevel level = area == null ? null : area.level();
        if (level == null) {
            Card.error(sender, area == null ? "There is no area called " + name + "." : "The world of " + name + " is not loaded.");
            return;
        }
        if (!area.model.equals(name) || !area.change.isEmpty()) {
            Card.error(sender, name + " is a copy of the model " + (area.model + " " + area.change).trim() + ". Update " + area.model + " instead.");
            return;
        }
        Areas.model(level, name, (model, error) -> {
            if (model == null) Card.error(sender, "Could not read " + name + ": " + error);
            else save(sender, name, level, new BlockPos(area.x, area.y, area.z), new BlockPos(area.x + model.sizeX - 1, area.y + model.sizeY - 1, area.z + model.sizeZ - 1), model.hasEntities());
        });
    }

    private static Consumer<Areas.Result> report(final CommandSender sender, final String title) {
        return result -> Card.line(sender, Card.DREAM, SPRITE, String.format(Locale.ROOT, "%s: %,d blocks changed in %d chunks, %d without changes. %.1f ms over %d tick(s).",
            title, result.blocks(), result.chunks(), result.skipped(), result.ms(), result.ticks()));
    }

    private static void reset(final CommandSender sender, final String name, final String[] args) {
        final List<String> options = Arrays.stream(args).skip(Math.min(3, args.length)).map(a -> a.toLowerCase(Locale.ROOT)).toList();
        Areas.reset(name, options.contains("now"), options.contains("full"), report(sender, name + " is back"), why -> Card.error(sender, "Could not reset: " + why + "."));
    }

    private static void place(final CommandSender sender, final String model, final String[] args) {
        final String name = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "";
        final int[] c = numbers(args, 4, 3);
        final World world = world(sender, args, c == null ? args.length : 7);
        final int from = c == null ? 4 : args.length > 7 && Bukkit.getWorld(args[7]) != null ? 8 : 7;
        final String changes = args.length > from ? String.join(" ", Arrays.asList(args).subList(from, args.length)) : "";
        final String wrong = com.dreamserver.world.ModelChange.wrong(changes);
        if (wrong != null) {
            Card.error(sender, "Could not place: " + wrong + ".");
            return;
        }
        if (!Areas.validName(name) || world == null || c == null && !(sender instanceof Player)) {
            Card.error(sender, "Usage: /dream model place <model> <area> [x y z] [world] [rotate:90 mirror:x ...]");
            return;
        }
        if (!Areas.modelExists(model)) {
            Card.error(sender, "There is no model called " + model + ".");
            return;
        }
        if (Areas.all().containsKey(name)) {
            Card.error(sender, "There is already an area called " + name + ".");
            return;
        }
        final BlockPos min = c != null ? new BlockPos(c[0], c[1], c[2]) : pos(((Player) sender).getLocation());
        Areas.place(model, changes, name, ((CraftWorld) world).getHandle(), min, result -> {
            report(sender, name + " placed at " + at(min)).accept(result);
            Card.line(sender, Card.DIM, SPRITE, "To take it back: /dream chunk undo, then /dream model forget " + name + ".");
        }, why -> Card.error(sender, "Could not place: " + why + "."));
    }

    private static void list(final CommandSender sender) {
        final Card card = Card.of(Card.DREAM, SPRITE, "Models", "areas and files").section("Areas");
        if (Areas.all().isEmpty()) card.bullet("none yet");
        Areas.all().forEach((name, area) -> card.clickable(name + (area.model.equals(name) ? "" : " (copy of " + (area.model + " " + area.change).trim() + ")") + ", " + area.x + " " + area.y + " " + area.z,
            "/dream model reset " + name, "Click to bring it back", false));
        card.section("Files");
        if (Areas.models().isEmpty()) card.bullet("none yet");
        for (final String model : Areas.models()) card.bullet(model + ", " + Card.bytes(Areas.fileSize(model)));
        card.send(sender);
    }

    private static void set(final CommandSender sender, final String name, final String[] args) {
        final Areas.Area area = Areas.all().get(name);
        if (area == null || args.length < 5) {
            Card.error(sender, area == null && !name.isEmpty() ? "There is no area called " + name + "." : "Usage: /dream model set <area> <" + String.join("|", AreaOptions.NAMES) + "> <value|off>");
            return;
        }
        final String option = args[3].toLowerCase(Locale.ROOT);
        try {
            AreaOptions.set(area, option, String.join(" ", Arrays.asList(args).subList(4, args.length)), sender instanceof final Player player ? player.getLocation() : null);
        } catch (final IllegalArgumentException ex) {
            Card.error(sender, "Not changed: " + ex.getMessage() + ".");
            return;
        }
        Card.line(sender, Card.DREAM, SPRITE, name + ": " + option + " is now " + (option.equals("message") ? area.message.isEmpty() ? "off" : area.message : AreaOptions.read(area).getOrDefault(option, "off")) + ".");
    }

    private static void info(final CommandSender sender, final String name) {
        final Areas.Area area = Areas.all().get(name);
        if (area == null) {
            Card.error(sender, "There is no area called " + name + ".");
            return;
        }
        final double broken = com.dreamserver.world.AreaClock.broken(area);
        final Card card = Card.of(Card.DREAM, SPRITE, name, "area").section("Information")
            .stat("Model", (area.model + " " + area.change).trim()).stat("Place", area.x + " " + area.y + " " + area.z);
        if (broken >= 0) card.stat("Broken", String.format(Locale.ROOT, "%.1f%%", broken * 100));
        card.section("Options");
        AreaOptions.read(area).forEach(card::stat);
        card.action("Click to bring it back", "/dream model reset " + name, "Changes only what is different").send(sender);
    }

    private static void copy(final CommandSender sender, final String model, final String[] args) {
        final String name = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "";
        final String changes = args.length > 4 ? String.join(" ", Arrays.asList(args).subList(4, args.length)) : "";
        if (!Areas.modelExists(model) || !Areas.validName(name) || changes.isEmpty()) {
            Card.error(sender, Areas.validName(model) && !Areas.modelExists(model) ? "There is no model called " + model + "." : "Usage: /dream model copy <model> <new> rotate:90 mirror:x flip swap:a=b theme:oak=spruce repeat:2x1x2 scale:2 crop");
            return;
        }
        if (Areas.modelExists(name)) {
            Card.error(sender, "There is already a model called " + name + ".");
            return;
        }
        Areas.saveCopy(net.minecraft.server.MinecraftServer.getServer().overworld(), model + " " + changes, name, (saved, error) -> {
            if (saved == null) Card.error(sender, "Could not copy: " + error + ".");
            else Card.line(sender, Card.DREAM, SPRITE, name + " saved, " + saved.sizeX + " x " + saved.sizeY + " x " + saved.sizeZ + ".");
        });
    }

    private static void delete(final CommandSender sender, final String model) {
        if (!Areas.modelExists(model)) {
            Card.error(sender, "There is no model called " + model + ".");
            return;
        }
        try {
            final List<String> used = Areas.delete(model);
            if (used.isEmpty()) Card.line(sender, Card.DREAM, SPRITE, "Model " + model + " deleted.");
            else Card.error(sender, model + " is used by " + String.join(", ", used) + ". Use /dream model forget <area> first.");
        } catch (final IOException ex) {
            Card.error(sender, "Could not delete " + model + ": " + ex.getMessage());
        }
    }

    static List<String> complete(final String[] args) {
        final List<String> out = new ArrayList<>();
        final String action = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 2) out.addAll(ACTIONS);
        else if (args.length == 3 && List.of("reset", "update", "forget", "set", "info").contains(action)) out.addAll(Areas.all().keySet());
        else if (args.length == 3 && List.of("place", "delete", "copy").contains(action)) out.addAll(Areas.models());
        else if (args.length == 4 && action.equals("set")) out.addAll(AreaOptions.NAMES);
        else if (args.length > 4 && action.equals("set")) out.addAll(args[3].equalsIgnoreCase("models") && args.length > 5 ? com.dreamserver.world.ModelChange.EXAMPLES : AreaOptions.examples(args[3].toLowerCase(Locale.ROOT)));
        else if (args.length > 4 && List.of("place", "copy").contains(action)) out.addAll(com.dreamserver.world.ModelChange.EXAMPLES);
        else if (args.length > 3 && action.equals("reset")) out.addAll(List.of("now", "full"));
        else if (args.length == 4 && action.equals("save")) out.add("entities");
        return out.stream().filter(s -> s.startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))).toList();
    }
}
