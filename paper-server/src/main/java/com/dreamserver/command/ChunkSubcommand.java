package com.dreamserver.command;

import com.dreamserver.ui.Card;
import com.dreamserver.world.ChunkJobs;
import com.dreamserver.world.ChunkTools;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

/** /dream chunk info|top|regen|undo|relight|resend|keep|release|kept|clear, in the chunk of the player or at "x z [world]" (chunk coordinates). */
final class ChunkSubcommand {

    private static final String SPRITE = "block/grass_block_side";
    private static final int MAX_REGEN = 8, MAX_RADIUS = 32;
    private static final UUID CONSOLE = new UUID(0, 0);
    static final List<String> ACTIONS = List.of("info", "top", "regen", "undo", "relight", "resend", "keep", "release", "kept", "clear");

    private record Place(ServerLevel level, int x, int z) {
        String at() {
            return "chunk " + this.x + ", " + this.z;
        }
    }

    private ChunkSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        final List<String> rest = new ArrayList<>(List.of(args).subList(Math.min(2, args.length), args.length));
        switch (action) {
            case "info" -> info(sender, rest);
            case "top" -> top(sender, rest);
            case "regen" -> regen(sender, rest);
            case "undo" -> undo(sender);
            case "relight", "resend" -> refresh(sender, rest, action.equals("relight"));
            case "keep", "release" -> keep(sender, rest, action.equals("keep"));
            case "kept" -> kept(sender);
            case "clear" -> clear(sender, rest);
            default -> Card.of(Card.BLOCKS, SPRITE, "Chunks", "tools for the chunk you are in")
                .description("From the console, or for another place, add the chunk coordinates and the world: x z world.")
                .controls(
                    "info", "What is in this chunk", "/dream chunk info",
                    "top", "The fullest loaded chunks", "/dream chunk top",
                    "regen [radius]", "Back to the original terrain", "/dream chunk regen ",
                    "undo", "Undo the last regeneration", "/dream chunk undo",
                    "relight [radius]", "Fix dark or bright spots", "/dream chunk relight ",
                    "resend [radius]", "Fix ghost blocks", "/dream chunk resend ",
                    "keep / release [radius]", "Keep it loaded, or stop", "/dream chunk keep ",
                    "kept", "List what is kept loaded", "/dream chunk kept",
                    "clear <what> [radius]", "Remove entities", "/dream chunk clear ")
                .send(sender);
        }
    }

    /** Takes "x z [world]" from the end of the arguments when there are two numbers; otherwise the player's chunk. */
    private static Place place(final CommandSender sender, final List<String> args) {
        World world = sender instanceof final Player player ? player.getWorld() : Bukkit.getWorlds().get(0);
        for (int i = args.size() - 1; i >= 0; i--) {
            if (args.get(i).matches("-?\\d+") || Bukkit.getWorld(args.get(i)) == null) continue;
            world = Bukkit.getWorld(args.remove(i));
            break;
        }
        final List<Integer> at = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) if (args.get(i).matches("-?\\d{1,7}")) at.add(i);
        final ServerLevel level = ((CraftWorld) world).getHandle();
        if (at.size() >= 2) { // [radius] x z, or x z
            final int zIndex = at.get(at.size() - 1), xIndex = at.get(at.size() - 2);
            final int x = Integer.parseInt(args.get(xIndex)), z = Integer.parseInt(args.get(zIndex));
            args.remove(zIndex);
            args.remove(xIndex);
            return new Place(level, x, z);
        }
        if (sender instanceof final Player player && player.getWorld() == world) return new Place(level, player.getLocation().getBlockX() >> 4, player.getLocation().getBlockZ() >> 4);
        Card.error(sender, "Say which chunk: x z [world], in chunk coordinates (block ÷ 16).");
        return null;
    }

    private static int radius(final CommandSender sender, final List<String> args, final int max) {
        for (final String arg : args) {
            if (!arg.matches("\\d{1,5}")) continue;
            final int radius = Integer.parseInt(arg);
            if (radius <= max) return radius;
            Card.error(sender, "The radius is in chunks, up to " + max + ".");
            return -1;
        }
        return 0;
    }

    private static UUID owner(final CommandSender sender) {
        return sender instanceof final Player player ? player.getUniqueId() : CONSOLE;
    }

    private static String count(final int radius) {
        final int n = (2 * radius + 1) * (2 * radius + 1);
        return n == 1 ? "1 chunk" : n + " chunks";
    }

    // ------------------------------------------------------------------ look

    private static void info(final CommandSender sender, final List<String> args) {
        final Place place = place(sender, args);
        if (place == null) return;
        final ChunkTools.Info info = ChunkTools.info(place.level, place.x, place.z);
        final Card card = Card.of(Card.BLOCKS, SPRITE, "Chunk " + place.x + ", " + place.z, place.level.getWorld().getName())
            .section("Place")
            .stat("Blocks", place.x * 16 + ", " + place.z * 16 + " to " + (place.x * 16 + 15) + ", " + (place.z * 16 + 15))
            .stat("Region file", "r." + (place.x >> 5) + "." + (place.z >> 5))
            .stat("Slime chunk", info.slime() ? "yes" : "no", info.slime() ? Card.GOOD : Card.VALUE);
        if (!info.loaded()) {
            card.stat("State", info.state(), Card.WARN).note("Not loaded: nothing inside to show.").send(sender);
            return;
        }
        card.stat("Biome here", info.biome()).section("State")
            .stat("Loaded as", info.state(), Card.GOOD)
            .stat("Players stayed near", time(info.inhabitedTicks() / 20))
            .statRaw("Kept loaded", Card.bool(info.kept()));
        if (!info.structures().isEmpty()) card.stat("Structures", String.join(", ", info.structures()));
        card.section("Inside").stat("Entities", info.entityCount(), info.entityCount() > 100 ? Card.WARN : Card.VALUE);
        if (!info.entities().isEmpty()) card.bullet(list(info.entities()));
        card.stat("Block entities", info.blockEntityCount(), info.blockEntityCount() > 200 ? Card.WARN : Card.VALUE);
        if (!info.blockEntities().isEmpty()) card.bullet(list(info.blockEntities()));
        final String at = " " + place.x + " " + place.z + " " + place.level.getWorld().getName();
        card.section("Controls")
            .clickable("Regenerate", "/dream chunk regen 0" + at, "Shows what would change before doing anything", false)
            .clickable("Relight", "/dream chunk relight 0" + at, "Calculates the light again", true)
            .clickable(info.kept() ? "Stop keeping it loaded" : "Keep it loaded", "/dream chunk " + (info.kept() ? "release" : "keep") + " 0" + at, "Works without players nearby", true)
            .send(sender);
    }

    private static String list(final Map<String, Integer> counts) {
        final List<String> out = new ArrayList<>();
        counts.forEach((name, n) -> {
            if (out.size() < 6) out.add(n + " " + name);
        });
        return String.join(", ", out) + (counts.size() > 6 ? "..." : "");
    }

    private static String time(final long seconds) {
        return seconds < 60 ? seconds + "s" : seconds < 3600 ? seconds / 60 + " min" : seconds / 3600 + " h " + seconds % 3600 / 60 + " min";
    }

    private static void top(final CommandSender sender, final List<String> args) {
        final List<ServerLevel> levels = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) if (args.isEmpty() || args.contains(world.getName())) levels.add(((CraftWorld) world).getHandle());
        final Card card = Card.of(Card.BLOCKS, SPRITE, "Fullest chunks", "entities and block entities, loaded chunks").section("Click to go there");
        int shown = 0;
        for (final ChunkTools.Full full : ChunkTools.fullest(levels, 10)) {
            shown++;
            final int x = full.pos().getMinBlockX() + 8, z = full.pos().getMinBlockZ() + 8;
            card.clickable(full.entities() + (full.entities() == 1 ? " entity, " : " entities, ") + full.blockEntities() + " block entities: " + full.pos().x() + ", " + full.pos().z() + " (" + full.level().getWorld().getName() + "), mostly " + full.most(),
                "/execute in " + full.level().dimension().identifier() + " run tp @s " + x + " " + (full.y() + 1) + " " + z, "Teleport to the middle of the chunk", true);
        }
        if (shown == 0) card.note("No loaded chunk has entities.");
        card.send(sender);
    }

    // ------------------------------------------------------------------ regenerate

    private static void regen(final CommandSender sender, final List<String> args) {
        if (args.contains("confirm")) {
            final long start = System.nanoTime();
            final ChunkJobs.Prepared applied = ChunkJobs.confirm(owner(sender), blocks -> Card.of(Card.BLOCKS, SPRITE, "Chunks regenerated", "done")
                .section("Result").stat("Blocks changed", blocks, Card.GOOD).stat("Time", (System.nanoTime() - start) / 1_000_000 + " ms")
                .action("Click to undo", "/dream chunk undo", "Brings back the blocks and what was in the containers, not the entities").send(sender));
            if (applied == null) Card.error(sender, "Nothing to confirm, or it was more than 3 minutes ago. Run /dream chunk regen again.");
            else Card.line(sender, Card.BLOCKS, SPRITE, "Regenerating " + applied.chunks() + (applied.chunks() == 1 ? " chunk..." : " chunks..."));
            return;
        }
        final boolean entities = args.remove("entities");
        final Place place = place(sender, args);
        if (place == null) return;
        final int radius = radius(sender, args, MAX_REGEN);
        if (radius < 0) return;
        Card.line(sender, Card.DIM, "item/clock_00", "Generating the original terrain of " + count(radius) + " apart, nothing changes yet...");
        ChunkJobs.prepare(owner(sender), place.level, place.x, place.z, radius, entities, prepared -> {
            if (prepared.blocks() == 0 && !entities) {
                Card.line(sender, Card.GOOD, SPRITE, "Nothing to do: " + count(radius) + (radius == 0 ? " is" : " are") + " already like the original.");
                return;
            }
            final Card card = Card.of(Card.BLOCKS, SPRITE, "Regenerate " + count(radius) + "?", "around " + place.at() + " in " + place.level.getWorld().getName())
                .section("What changes").stat("Blocks", String.format(Locale.ROOT, "%,d", prepared.blocks()), Card.WARN);
            prepared.mostly().forEach(card::bullet);
            card                .stat("Containers with items", prepared.containers(), prepared.containers() > 0 ? Card.BAD : Card.VALUE)
                .stat("Entities", entities ? "replaced by the original ones" : "stay as they are", entities ? Card.BAD : Card.VALUE);
            if (prepared.containers() > 0) card.note("What is in those containers is lost (undo brings it back until a restart).");
            card.action("Click to confirm", "/dream chunk regen confirm", "Can be undone with /dream chunk undo until the server restarts").send(sender);
        }, error -> Card.error(sender, "The terrain could not be generated; see the server log. Nothing was changed."));
    }

    private static void undo(final CommandSender sender) {
        final int chunks = ChunkJobs.undo(blocks -> Card.line(sender, Card.GOOD, SPRITE, "Undone: " + blocks + " blocks are back."));
        if (chunks == 0) Card.error(sender, "Nothing to undo. Regenerations are remembered until the server restarts.");
        else if (chunks < 0) Card.error(sender, "A regeneration is still running. Try again in a moment.");
    }

    // ------------------------------------------------------------------ light, packets, loading

    private static void refresh(final CommandSender sender, final List<String> args, final boolean light) {
        final Place place = place(sender, args);
        if (place == null) return;
        final int radius = radius(sender, args, MAX_RADIUS);
        if (radius < 0) return;
        if (light) {
            final int n = ChunkTools.relight(place.level, place.x, place.z, radius, done -> Card.line(sender, Card.GOOD, "item/glowstone_dust", "Light calculated again in " + done + (done == 1 ? " chunk." : " chunks.")));
            Card.line(sender, Card.DIM, "item/clock_00", "Calculating the light of " + n + (n == 1 ? " loaded chunk..." : " loaded chunks..."));
        } else {
            final int n = ChunkTools.resend(place.level, place.x, place.z, radius);
            Card.line(sender, Card.GOOD, SPRITE, n + (n == 1 ? " chunk" : " chunks") + " sent again to the players who see " + (n == 1 ? "it." : "them."));
        }
    }

    private static void keep(final CommandSender sender, final List<String> args, final boolean keep) {
        final Place place = place(sender, args);
        if (place == null) return;
        final int radius = radius(sender, args, 8);
        if (radius < 0) return;
        final int n = ChunkTools.keep(place.level, place.x, place.z, radius, keep);
        Card.line(sender, keep ? Card.GOOD : Card.WARN, SPRITE, n == 0 ? (keep ? "Already kept loaded." : "It was not kept loaded.") : n + (n == 1 ? " chunk" : " chunks") + (keep ? " now stay loaded, also after a restart." : " can unload again."));
    }

    private static void kept(final CommandSender sender) {
        final Card card = Card.of(Card.BLOCKS, SPRITE, "Kept loaded", "they run without players nearby");
        int total = 0;
        for (final World world : Bukkit.getWorlds()) {
            final ServerLevel level = ((CraftWorld) world).getHandle();
            final var chunks = level.getForceLoadedChunks();
            if (chunks.isEmpty()) continue;
            card.section(world.getName() + ": " + chunks.size());
            int shown = 0;
            for (final long key : chunks) {
                total++;
                if (shown++ >= 10) continue;
                final int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
                card.clickable(x + ", " + z + " (blocks " + x * 16 + ", " + z * 16 + ")", "/dream chunk release 0 " + x + " " + z + " " + world.getName(), "Fill in the command that releases it", false);
            }
            if (chunks.size() > 10) card.note("and " + (chunks.size() - 10) + " more");
        }
        if (total == 0) card.note("None. /forceload and plugins may also keep chunks loaded; plugins are not listed here.");
        card.send(sender);
    }

    // ------------------------------------------------------------------ entities

    private static void clear(final CommandSender sender, final List<String> args) {
        final boolean sure = args.remove("confirm");
        final ChunkTools.Kind kind = args.isEmpty() ? null : ChunkTools.Kind.of(args.remove(0));
        if (kind == null) {
            Card.error(sender, "Usage: /dream chunk clear <items|xp|monsters|animals|all> [radius]");
            return;
        }
        final Place place = place(sender, args);
        if (place == null) return;
        final int radius = radius(sender, args, MAX_RADIUS);
        if (radius < 0) return;
        final List<Entity> found = ChunkTools.find(place.level, place.x, place.z, radius, kind);
        if (found.isEmpty()) {
            Card.line(sender, Card.GOOD, SPRITE, "Nothing to remove.");
            return;
        }
        if (!sure) {
            Card.of(Card.BLOCKS, SPRITE, "Remove " + found.size() + (found.size() == 1 ? " entity?" : " entities?"), "around " + place.at())
                .section("What goes").bullet(list(ChunkTools.count(found)))
                .note("Players, named and tamed ones always stay. This cannot be undone.")
                .action("Click to confirm", "/dream chunk clear " + kind.name().toLowerCase(Locale.ROOT) + " " + radius + " " + place.x + " " + place.z + " " + place.level.getWorld().getName() + " confirm", "Removes them without drops").send(sender);
            return;
        }
        found.forEach(Entity::discard);
        Card.line(sender, Card.GOOD, SPRITE, "Removed " + found.size() + ": " + list(ChunkTools.count(found)) + ".");
    }

    static List<String> complete(final String[] args) {
        final String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        final List<String> out = new ArrayList<>();
        if (args.length == 2) out.addAll(ACTIONS);
        else switch (args[1].toLowerCase(Locale.ROOT)) {
            case "regen" -> out.addAll(List.of("0", "1", "2", "entities", "confirm"));
            case "relight", "resend" -> out.addAll(List.of("0", "2", "5", "10"));
            case "keep", "release" -> out.addAll(List.of("0", "1", "2"));
            case "clear" -> out.addAll(args.length == 3 ? List.of("items", "xp", "monsters", "animals", "all") : List.of("0", "1", "5"));
            case "top" -> {
                for (final World world : Bukkit.getWorlds()) out.add(world.getName());
            }
            default -> {
            }
        }
        return out.stream().filter(s -> s.startsWith(last)).toList();
    }
}
