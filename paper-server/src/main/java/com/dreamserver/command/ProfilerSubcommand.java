package com.dreamserver.command;

import com.dreamserver.profiler.DreamProfiler;
import com.dreamserver.profiler.ProfilerWeb;
import com.dreamserver.template.GlobalSettings;
import com.dreamserver.ui.Card;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.CommandSender;
import org.jspecify.annotations.Nullable;

/** /dream profiler start [minutes] | stop | status | open */
final class ProfilerSubcommand {

    static final List<String> ACTIONS = List.of("start", "stop", "status", "open", "memory");
    private static final String ACCENT = "#C8F031"; // the Dream Profiler lime (same as the viewer)
    private static final String ICON = "item/spyglass";

    private ProfilerSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        switch (action) {
            case "start" -> start(sender, args.length > 2 ? parse(args[2]) : 0);
            case "stop" -> stop(sender);
            case "memory" -> memory(sender, args.length > 2 ? parse(args[2]) : 0);
            case "open" -> open(sender);
            case "status" -> status(sender);
            default -> Card.error(sender, "Usage: /dream profiler <start [minutes]|stop|status|open|memory [minutes]>");
        }
    }

    private static int parse(final String text) {
        try {
            return Math.max(1, Math.min(24 * 60, Integer.parseInt(text)));
        } catch (final NumberFormatException ex) {
            return 0;
        }
    }

    private static void start(final CommandSender sender, final int minutes) {
        final int max = minutes > 0 ? minutes : GlobalSettings.INSTANCE.profilerMaxMinutes;
        if (!DreamProfiler.start(sender.getName(), max, id -> finished(sender, id))) {
            Card.error(sender, "The profiler is already running. Use /dream profiler stop.");
            return;
        }
        Card.of(ACCENT, ICON, "Dream Profiler", "recording")
            .description("Recording CPU, ticks, memory, GC and locks. The server keeps running normally.")
            .section("Session")
            .stat("Stops by itself", "in " + max + " min", Card.WHITE)
            .stat("Sample every", GlobalSettings.INSTANCE.profilerIntervalMs + " ms")
            .controls(
                "/dream profiler stop", "Stop and build the report", "/dream profiler stop",
                "/dream profiler status", "See what was recorded", "/dream profiler status")
            .send(sender);
    }

    private static void memory(final CommandSender sender, final int minutes) {
        final int length = minutes > 0 ? Math.min(60, minutes) : 3;
        final boolean started = com.dreamserver.profiler.MemoryAnalyzer.start(sender.getName(), length, id ->
            net.minecraft.server.MinecraftServer.getServer().execute(() -> {
                if (id == null) Card.error(sender, "The memory analysis failed. See the server log.");
                else finished(sender, id);
            }));
        if (!started) {
            Card.error(sender, "A recording or a memory analysis is already running.");
            return;
        }
        Card.of(ACCENT, ICON, "Dream Profiler", "memory analysis")
            .description("Counts every object now and again at the end, and finds out who holds the new ones.")
            .section("Analysis")
            .stat("Ready", "in " + length + " min", Card.WHITE)
            .stat("Pauses", "short freeze now and at the end", Card.WARN)
            .send(sender);
    }

    private static void stop(final CommandSender sender) {
        final String id = DreamProfiler.stop();
        if (id == null && background(sender, 5)) return;
        if (id == null) {
            Card.error(sender, "The profiler is not running. Use /dream profiler start.");
            return;
        }
        finished(sender, id);
    }

    private static void finished(final CommandSender sender, final String id) {
        final Card card = Card.of(ACCENT, ICON, "Dream Profiler", "report ready")
            .section("Report")
            .stat("Id", id, Card.WHITE)
            .stat("File", "profiler/" + id + ".json.gz");
        link(card, id);
        card.send(sender);
    }

    /** Saves what is being recorded in the background and shows it as soon as it is written. */
    private static boolean background(final CommandSender sender, final int leastSeconds) {
        if (!DreamProfiler.saveBackground(leastSeconds, id -> net.minecraft.server.MinecraftServer.getServer().execute(() -> open(sender, id)))) return false;
        Card.line(sender, ACCENT, ICON, "Saving what was recorded in the background, the link comes in a moment...");
        return true;
    }

    private static void open(final CommandSender sender) {
        final String latest = DreamProfiler.reports().stream().findFirst().orElse(null);
        if (!background(sender, latest == null ? 5 : 60)) open(sender, latest);
    }

    private static void open(final CommandSender sender, final @Nullable String id) {
        final Card card = Card.of(ACCENT, ICON, "Dream Profiler", "reports");
        card.section("Latest").stat("Report", id == null ? "none yet" : id, id == null ? Card.WARN : Card.WHITE);
        link(card, id);
        card.send(sender);
        if (ProfilerWeb.enabled() && sender instanceof org.bukkit.command.ConsoleCommandSender) sender.sendMessage(ProfilerWeb.link(id)); // nothing to click there
    }

    private static void link(final Card card, final @Nullable String id) {
        if (ProfilerWeb.enabled()) {
            card.link("Click to open the report in the browser!", ProfilerWeb.link(id), "Opens " + ProfilerWeb.url());
        } else {
            card.note("Viewer off: set profiler.web.enabled: true in dream.yml and restart.");
        }
    }

    private static void status(final CommandSender sender) {
        final DreamProfiler.Status status = DreamProfiler.status();
        final Card card = Card.of(ACCENT, ICON, "Dream Profiler", status == null ? "idle" : "recording");
        if (status == null) {
            final long background = DreamProfiler.backgroundSeconds();
            card.description(background < 0 ? "Not recording. Start a session while the lag happens." : "Recording in the background. Start a session for exact timings of mobs, chunks and plugins.")
                .section("Background")
                .stat("State", background < 0 ? "off" : "recording for " + (background < 120 ? background + " s" : background / 60 + " min"), background < 0 ? Card.DIM : Card.GOOD)
                .section("Reports")
                .stat("Saved", DreamProfiler.reports().size())
                .statRaw("Viewer", Card.bool(ProfilerWeb.enabled()))
                .controls(
                    "/dream profiler start [min]", "Start recording", "/dream profiler start ",
                    "/dream profiler open", "See what was recorded", "/dream profiler open");
        } else {
            card.section("Session")
                .stat("Started by", status.startedBy(), Card.WHITE)
                .stat("Recording", status.elapsedSeconds() + " s of " + status.maxSeconds() + " s")
                .stat("Ticks", status.ticks())
                .stat("CPU samples", status.samples())
                .controls("/dream profiler stop", "Stop and build the report", "/dream profiler stop");
        }
        final DreamProfiler.BlackBoxStatus box = DreamProfiler.blackBoxStatus();
        card.section("Black box");
        if (box == null) {
            card.stat("State", "off", Card.DIM).note("Records lag by itself: profiler.black-box.enabled in dream.yml.");
        } else {
            card.stat("State", box.recordingLag() ? "recording lag" : "watching", box.recordingLag() ? Card.WARN : Card.GOOD)
                .stat("Reports since start", box.reports());
            if (box.cooldownSeconds() > 0) card.stat("Next report allowed", "in " + box.cooldownSeconds() + " s");
        }
        card.send(sender);
    }
}
