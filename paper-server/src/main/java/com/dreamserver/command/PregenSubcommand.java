package com.dreamserver.command;

import com.dreamserver.ui.Card;
import com.dreamserver.world.Pregen;
import com.dreamserver.world.PregenArea;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

/** /dream pregen start <radius|border> [square|circle] [here|spawn|x z] [world] | status | pause | resume | cancel */
final class PregenSubcommand {

    private static final String SPRITE = "item/filled_map";
    static final List<String> ACTIONS = List.of("start", "status", "pause", "resume", "cancel");

    private PregenSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        switch (action) {
            case "start" -> start(sender, args);
            case "status" -> status(sender);
            case "pause", "resume", "cancel" -> change(sender, action, args.length > 2 ? args[2] : null);
            default -> Card.error(sender, "Usage: /dream pregen <start|status|pause|resume|cancel>");
        }
    }

    private static void start(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            Card.of(Card.DREAM, SPRITE, "Pre-generation", "terrain before players arrive")
                .description("Generates the chunks around a point while the server runs. It slows down by itself when the tick gets heavy.")
                .controls(
                    "start 5000", "5000 blocks each way", "/dream pregen start 5000",
                    "start 5000 circle spawn", "A circle around the spawn", "/dream pregen start 5000 circle spawn",
                    "start border", "Everything inside the world border", "/dream pregen start border")
                .send(sender);
            return;
        }
        World world = sender instanceof final Player player ? player.getWorld() : Bukkit.getWorlds().get(0);
        boolean circle = false, spawn = !(sender instanceof Player);
        final List<Integer> numbers = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            final String arg = args[i];
            if (arg.equalsIgnoreCase("circle")) circle = true;
            else if (arg.equalsIgnoreCase("square")) circle = false;
            else if (arg.equalsIgnoreCase("spawn")) spawn = true;
            else if (arg.equalsIgnoreCase("here")) spawn = false;
            else if (arg.matches("-?\\d{1,8}")) numbers.add(Integer.parseInt(arg));
            else if (Bukkit.getWorld(arg) != null) world = Bukkit.getWorld(arg);
            else {
                Card.error(sender, "I do not know '" + arg + "'. Use square, circle, here, spawn, x z, or the name of a world.");
                return;
            }
        }
        if (numbers.size() != 0 && numbers.size() != 2) {
            Card.error(sender, "A center needs two numbers: x z.");
            return;
        }
        final ServerLevel level = ((CraftWorld) world).getHandle();
        final Pregen old = Pregen.of(level);
        if (old != null) {
            Card.error(sender, world.getName() + " already has a pre-generation" + (old.paused() ? " (paused). Use resume or cancel first." : " running. Cancel it first."));
            return;
        }
        final int x, z;
        final double radius;
        if (args[2].equalsIgnoreCase("border")) {
            final org.bukkit.WorldBorder border = world.getWorldBorder();
            x = border.getCenter().getBlockX();
            z = border.getCenter().getBlockZ();
            radius = border.getSize() / 2;
        } else {
            if (!args[2].matches("\\d{1,8}")) {
                Card.error(sender, "The radius is in blocks, for example 5000, or 'border'.");
                return;
            }
            final org.bukkit.Location center = !numbers.isEmpty() ? new org.bukkit.Location(world, numbers.get(0), 0, numbers.get(1))
                : spawn || !(sender instanceof Player) || ((Player) sender).getWorld() != world ? world.getSpawnLocation() : ((Player) sender).getLocation();
            x = center.getBlockX();
            z = center.getBlockZ();
            radius = Integer.parseInt(args[2]);
        }
        final double chunks = Math.ceil(radius / 16);
        if (chunks < 1 || chunks > Pregen.MAX_RADIUS) {
            Card.error(sender, "The radius must be from 16 to " + Pregen.MAX_RADIUS * 16 + " blocks" + (args[2].equalsIgnoreCase("border") ? "; this world border is bigger than that." : "."));
            return;
        }
        final PregenArea area = new PregenArea(circle, x >> 4, z >> 4, (int) chunks);
        final long disk = area.chunks() * 6 * 1024; // what a fresh chunk takes on average, all files together
        final long free = Pregen.folder(level).toFile().getUsableSpace();
        Pregen.start(level, area);
        final Card card = Card.of(Card.DREAM, SPRITE, "Pre-generation started", world.getName())
            .section("Area")
            .stat("Shape", (circle ? "circle" : "square") + ", " + (int) chunks * 16 + " blocks each way")
            .stat("Center", x + ", " + z)
            .stat("Chunks", String.format(Locale.ROOT, "%,d", area.chunks()))
            .stat("Disk, about", Card.bytes(disk), disk > free * 0.8 ? Card.BAD : Card.VALUE);
        if (disk > free * 0.8) card.note("The disk has only " + Card.bytes(free) + " free.");
        card.action("Click to see the progress", "/dream pregen status", "Speed, time left and what slows it down").send(sender);
    }

    private static void status(final CommandSender sender) {
        if (Pregen.jobs().isEmpty()) {
            final Card card = Card.of(Card.DREAM, SPRITE, "Pre-generation", "nothing running");
            boolean any = false;
            for (final World world : Bukkit.getWorlds()) {
                for (final PregenArea area : PregenArea.keptAreas(Pregen.folder(((CraftWorld) world).getHandle()))) {
                    if (!any) card.section("Done before");
                    any = true;
                    card.stat(world.getName(), (area.circle() ? "circle" : "square") + " of " + area.radius() * 16 + " blocks at " + area.centerX() * 16 + ", " + area.centerZ() * 16);
                }
            }
            card.controls("/dream pregen start <radius>", "Generate around you", "/dream pregen start ").send(sender);
            return;
        }
        for (final Pregen job : Pregen.jobs()) {
            final double done = job.done() / (double) Math.max(1, job.total());
            final Card card = Card.of(Card.DREAM, SPRITE, "Pre-generation", job.level().getWorld().getName())
                .section("Progress")
                .statRaw("Done", Card.bar(done, Card.GOOD) + " " + Card.color(Card.WHITE, String.format(Locale.ROOT, "%.1f%%", done * 100)))
                .stat("Chunks", String.format(Locale.ROOT, "%,d of %,d", job.done(), job.total()))
                .stat("New", String.format(Locale.ROOT, "%,d", job.generated()), Card.GOOD)
                .stat("Already there", String.format(Locale.ROOT, "%,d", job.existing()));
            if (job.failed() > 0) card.stat("Failed", job.failed(), Card.BAD);
            card.section("Now");
            if (job.paused()) card.stat("State", "paused", Card.WARN);
            else if (job.waiting()) card.stat("State", "waiting for the other world", Card.WARN);
            else card.stat("Speed", Math.round(job.speed()) + " chunks/s").stat("Time left", Pregen.time(job.secondsLeft()))
                .stat("Limited by", job.slowedBy() == null ? "processor and disk" : job.slowedBy(), job.slowedBy() == null ? Card.VALUE : Card.WARN);
            final String world = " " + job.level().getWorld().getName();
            card.section("Controls")
                .clickable(job.paused() ? "Resume" : "Pause", "/dream pregen " + (job.paused() ? "resume" : "pause") + world, "The progress is kept", true)
                .clickable("Cancel", "/dream pregen cancel" + world, "What was generated stays", false)
                .send(sender);
        }
    }

    private static void change(final CommandSender sender, final String action, final String worldName) {
        Pregen job = null;
        if (worldName != null) {
            final World world = Bukkit.getWorld(worldName);
            job = world == null ? null : Pregen.of(((CraftWorld) world).getHandle());
        } else if (Pregen.jobs().size() == 1) {
            job = Pregen.jobs().get(0);
        } else if (sender instanceof final Player player) {
            job = Pregen.of(((CraftWorld) player.getWorld()).getHandle());
        }
        if (job == null) {
            Card.error(sender, Pregen.jobs().isEmpty() ? "No pre-generation is running." : "Say which world: /dream pregen " + action + " <world>");
            return;
        }
        final String name = job.level().getWorld().getName();
        switch (action) {
            case "pause" -> {
                job.pause(true);
                Card.line(sender, Card.WARN, SPRITE, "Pre-generation of " + name + " paused at " + job.done() + " chunks.");
            }
            case "resume" -> {
                job.pause(false);
                Card.line(sender, Card.GOOD, SPRITE, "Pre-generation of " + name + " goes on.");
            }
            default -> {
                job.cancel();
                Card.line(sender, Card.WARN, SPRITE, "Pre-generation of " + name + " cancelled. The " + job.done() + " chunks already done stay.");
            }
        }
    }

    static List<String> complete(final String[] args) {
        final String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        final List<String> out = new ArrayList<>();
        if (args.length == 2) out.addAll(ACTIONS);
        else if (args[1].equalsIgnoreCase("start")) {
            if (args.length == 3) out.addAll(List.of("1000", "2500", "5000", "10000", "border"));
            else {
                out.addAll(List.of("square", "circle", "here", "spawn"));
                for (final World world : Bukkit.getWorlds()) out.add(world.getName());
            }
        } else if (args.length == 3) for (final Pregen job : Pregen.jobs()) out.add(job.level().getWorld().getName());
        return out.stream().filter(s -> s.startsWith(last)).toList();
    }
}
