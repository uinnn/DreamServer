package com.dreamserver.command;

import com.dreamserver.ui.Card;
import com.dreamserver.world.AreaModel;
import com.dreamserver.world.Areas;
import com.dreamserver.world.Instances;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /dream instance: worlds made from a model that live only in memory. */
final class InstanceSubcommand {

    private static final String SPRITE = "item/ender_pearl";
    private static final List<String> ACTIONS = List.of("create", "visit", "leave", "reset", "save", "expire", "remove", "list");

    private InstanceSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String name = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "", other = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "";
        final Instances.Instance instance = Instances.all().get(name);
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (List.of("visit", "reset", "save", "expire").contains(action) && instance == null) {
            Card.error(sender, name.isEmpty() ? "Usage: /dream instance " + action + " <world>" : "There is no world called " + name + " made from a model.");
            return;
        }
        switch (action) {
            case "create" -> create(sender, name, other, args.length > 4 ? String.join(" ", List.of(args).subList(4, args.length)) : "");
            case "expire" -> {
                try {
                    Instances.expire(name, other.equals("off") ? 0 : com.dreamserver.world.AreaOptions.seconds(other));
                    Card.line(sender, Card.DREAM, SPRITE, name + (Instances.expires(name) == 0 ? " stays until it is removed." : " is removed after being empty for " + com.dreamserver.world.AreaOptions.time(Instances.expires(name)) + "."));
                } catch (final IllegalArgumentException ex) {
                    Card.error(sender, "Usage: /dream instance expire <world> <time|off>; " + ex.getMessage() + ".");
                }
            }
            case "visit" -> {
                if (sender instanceof final Player player) Instances.visit(player, instance);
                else Card.error(sender, "Only players can visit a world.");
            }
            case "leave" -> {
                if (!(sender instanceof final Player player) || !Instances.leave(player)) Card.error(sender, "You are not in a world made from a model.");
            }
            case "reset" -> Areas.reset(instance.area(), name, other.equals("now"), false,
                result -> Card.line(sender, Card.DREAM, SPRITE, String.format(Locale.ROOT, "%s is back: %,d blocks changed. %.1f ms over %d tick(s).", name, result.blocks(), result.ms(), result.ticks())),
                why -> Card.error(sender, "Could not reset: " + why + "."));
            case "save" -> save(sender, instance, other);
            case "remove" -> {
                final long start = System.nanoTime();
                final String why = Instances.remove(name);
                if (why == null) Card.line(sender, Card.DREAM, SPRITE, String.format(Locale.ROOT, "World %s is gone (%.1f ms).", name, (System.nanoTime() - start) / 1e6));
                else Card.error(sender, "Could not remove: " + why + ".");
            }
            case "list" -> list(sender);
            default -> help(sender);
        }
    }

    private static void help(final CommandSender sender) {
        Card.of(Card.DREAM, SPRITE, "Instances", "worlds in memory")
            .description("Copies of a model, each one a world of its own. Nothing is written to disk.")
            .controls("/dream instance create <world> <model>", "A new copy", "/dream instance create ",
                "/dream instance visit <world>", "Go there", "/dream instance visit ",
                "/dream instance leave", "Back to where you were", "/dream instance leave",
                "/dream instance reset <world>", "Like new (add: now)", "/dream instance reset ",
                "/dream instance save <world> <model>", "Keep it as a new model", "/dream instance save ",
                "/dream instance expire <world> <time>", "Remove it when nobody is in", "/dream instance expire ",
                "/dream instance remove <world>", "Throw the copy away", "/dream instance remove ",
                "/dream instance list", "Worlds and memory", "/dream instance list")
            .send(sender);
    }

    private static void create(final CommandSender sender, final String name, final String model, final String changes) {
        if (!Areas.validName(name) || model.isEmpty()) {
            Card.error(sender, "Usage: /dream instance create <world> <model>. Names use a-z, 0-9, _ and -.");
            return;
        }
        if (!Areas.modelExists(model)) {
            Card.error(sender, "There is no model called " + model + ". See /dream model list.");
            return;
        }
        Instances.create(name, (model + " " + changes).trim(), (instance, error) -> {
            if (instance == null) {
                Card.error(sender, "Could not create " + name + ": " + error + ".");
                return;
            }
            Card.of(Card.DREAM, SPRITE, name, "world in memory").section("Information")
                .stat("Model", instance.model()).stat("Made in", String.format(Locale.ROOT, "%.1f ms", instance.createdMs()))
                .action("Click to visit", "/dream instance visit " + name, "Lost when the server stops").send(sender);
        });
    }

    private static void save(final CommandSender sender, final Instances.Instance instance, final String model) {
        if (!Areas.validName(model) || Areas.modelExists(model) || Areas.all().containsKey(model)) {
            Card.error(sender, Areas.validName(model) ? "There is already a model or an area called " + model + "." : "Usage: /dream instance save <world> <new model>");
            return;
        }
        final Areas.Area a = instance.area();
        final AreaModel size = instance.shape();
        Areas.save(model, instance.level(), new BlockPos(a.x, a.y, a.z), new BlockPos(a.x + size.sizeX - 1, a.y + size.sizeY - 1, a.z + size.sizeZ - 1), size.hasEntities(), false, (saved, error) -> {
            if (saved == null) Card.error(sender, "Could not save " + model + ": " + error + ".");
            else Card.line(sender, Card.DREAM, SPRITE, instance.name() + " saved as the model " + model + ", " + Card.bytes(Areas.fileSize(model)) + ".");
        });
    }

    private static void list(final CommandSender sender) {
        final Card card = Card.of(Card.DREAM, SPRITE, "Instances", "worlds in memory").section("Worlds");
        if (Instances.all().isEmpty()) card.bullet("none now");
        Instances.all().values().forEach(i -> {
            final long[] size = i.size();
            card.clickable(i.name() + " (" + i.model() + "), " + i.world().getPlayers().size() + " players, " + size[0] + " chunks of its own, " + Card.bytes(size[1]), "/dream instance visit " + i.name(), "Click to visit", false);
        });
        card.send(sender);
    }

    static List<String> complete(final String[] args) {
        final List<String> out = new ArrayList<>();
        final String action = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 2) out.addAll(ACTIONS);
        else if (args.length == 3 && List.of("visit", "reset", "save", "expire", "remove").contains(action)) out.addAll(Instances.all().keySet());
        else if (args.length == 4 && action.equals("create")) out.addAll(Areas.models());
        else if (args.length > 4 && action.equals("create")) out.addAll(com.dreamserver.world.ModelChange.EXAMPLES);
        else if (args.length == 4 && action.equals("expire")) out.addAll(List.of("30s", "5m", "off"));
        else if (args.length == 4 && action.equals("reset")) out.add("now");
        return out.stream().filter(s -> s.startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))).toList();
    }
}
