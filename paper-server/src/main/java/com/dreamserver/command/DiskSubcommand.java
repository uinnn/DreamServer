package com.dreamserver.command;

import com.dreamserver.storage.DiskAnalyzer;
import com.dreamserver.ui.Card;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** /dream disk [world|chunks|report] - where the disk space goes and what each storage technique would save. */
final class DiskSubcommand {

    static final List<String> ACTIONS = List.of("world", "chunks", "report");
    private static final String A = Card.DISK;

    private DiskSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "overview";
        final Path server = Path.of(".").toAbsolutePath().normalize();
        switch (action) {
            case "overview" -> async(sender, "Measuring the server folder", () -> overview(sender, server));
            case "world" -> {
                final Path world = world(sender, server, args.length > 2 ? args[2] : null);
                if (world != null) async(sender, "Reading the region files of " + world.getFileName(), () -> world(sender, world));
            }
            case "chunks" -> {
                final Path world = world(sender, server, args.length > 2 ? args[2] : null);
                final int samples = args.length > 3 ? parse(args[3]) : 2000;
                if (world != null) async(sender, "Analysing " + samples + " chunks of " + world.getFileName() + " (takes a moment)", () -> chunks(sender, world, samples));
            }
            case "report" -> async(sender, "Writing a full report of every world", () -> report(sender, server));
            default -> help(sender);
        }
    }

    // ------------------------------------------------------------------ views

    private static void overview(final CommandSender sender, final Path server) throws IOException {
        final List<DiskAnalyzer.Entry> top = DiskAnalyzer.topLevel(server);
        final long total = top.stream().mapToLong(DiskAnalyzer.Entry::bytes).sum();
        final Card card = Card.of(A, "item/chest_minecart", "Disk usage", "server folder")
            .section("Total").stat("Size", Card.bytes(total), Card.WHITE);
        card.section("Largest");
        for (final DiskAnalyzer.Entry e : top.subList(0, Math.min(8, top.size()))) {
            card.raw(Card.bar(total == 0 ? 0 : (double) e.bytes() / total, A) + " <" + Card.WHITE + ">" + Card.esc(e.name())
                + " <" + Card.VALUE + ">" + Card.bytes(e.bytes()) + " <" + Card.DIM + ">(" + Card.percent(total == 0 ? 0 : (double) e.bytes() / total) + ")");
        }
        card.section("Worlds");
        for (final DiskAnalyzer.WorldFolders w : DiskAnalyzer.worlds(server)) {
            card.clickable(w.world() + " - " + Card.bytes(w.total()), "/dream disk world " + w.world(), "Show where " + w.world() + " spends its space", true);
        }
        card.controls(
            "/dream disk world <world>", "Region files and waste", "/dream disk world ",
            "/dream disk chunks <world>", "Chunk content and savings", "/dream disk chunks ",
            "/dream disk report", "Full report to a file", "/dream disk report");
        card.send(sender);
    }

    private static void world(final CommandSender sender, final Path world) throws IOException {
        final DiskAnalyzer.WorldFolders folders = DiskAnalyzer.folders(world);
        final Card card = Card.of(A, "item/filled_map", world.getFileName().toString(), "world storage");
        if (folders != null) {
            card.section("Folders").stat("Total", Card.bytes(folders.total()), Card.WHITE);
            for (final DiskAnalyzer.Entry e : folders.parts().subList(0, Math.min(8, folders.parts().size()))) {
                card.raw(Card.bar(folders.total() == 0 ? 0 : (double) e.bytes() / folders.total(), A) + " <" + Card.WHITE + ">" + Card.esc(e.name())
                    + " <" + Card.VALUE + ">" + Card.bytes(e.bytes()));
            }
        }
        for (final String kind : new String[] {"region", "entities", "poi"}) {
            final DiskAnalyzer.Layout l = DiskAnalyzer.layout(world, kind);
            if (l.files == 0) continue;
            final double waste = l.fileBytes == 0 ? 0 : (double) l.wasted() / l.fileBytes;
            card.section(kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1) + " files")
                .stat("Files", l.files + " (" + Card.bytes(l.fileBytes) + ")")
                .stat("Chunks", l.chunks)
                .stat("Useful data", Card.bytes(l.payloadBytes), Card.GOOD)
                .stat("Sector padding", Card.bytes(l.paddingBytes), Card.BAD)
                .stat("Free sectors", Card.bytes(l.freeSectorBytes), Card.BAD)
                .statRaw("Wasted", Card.bar(waste, Card.BAD) + " " + Card.color(waste > 0.25 ? Card.BAD : Card.WARN, Card.percent(waste)))
                .stat("Compression", formatCounts(l.compression));
            if (l.externalChunks > 0) card.stat("Oversized (.mcc)", l.externalChunks + " chunks, " + Card.bytes(l.externalBytes), Card.WARN);
        }
        card.note("Wasted = 4 KiB sector rounding + unused sectors.");
        card.action("Click to analyse the chunk content", "/dream disk chunks " + world.getFileName(), "Field weights, virgin chunks and estimated savings");
        card.send(sender);
    }

    private static void chunks(final CommandSender sender, final Path world, final int samples) throws IOException {
        final DiskAnalyzer.Content c = DiskAnalyzer.content(world, samples);
        if (c.chunks == 0) {
            Card.error(sender, "No terrain chunks found in " + world.getFileName() + ".");
            return;
        }
        final DiskAnalyzer.Layout layout = DiskAnalyzer.layout(world, "region");
        final Card card = Card.of(A, "item/spyglass", world.getFileName() + " - " + c.chunks + " chunks", "chunk content");
        card.section("Overview")
            .stat("Average chunk", Card.bytes(c.rawBytes / c.chunks) + " raw, " + Card.bytes(c.deflate / c.chunks) + " deflate")
            .statRaw("Virgin chunks", Card.color(Card.WHITE, c.virgin + "/" + c.chunks) + " " + Card.color(Card.DIM, "(" + Card.percent((double) c.virgin / c.chunks) + ", never visited)"))
            .statRaw("Air-only sections", Card.color(Card.WHITE, Card.percent(c.sections == 0 ? 0 : (double) c.airSections / c.sections)) + " " + Card.color(Card.DIM, "of " + c.sections));
        card.section("Weight per field (uncompressed)");
        weights(card, c.fields, c.rawBytes, 6);
        card.section("Inside sections");
        weights(card, c.sectionFields, c.rawBytes, 5);
        card.section("Estimated savings (on this data)");
        saving(card, "No light", c.deflate, c.noLight);
        saving(card, "No heightmaps", c.deflate, c.noHeightmaps);
        saving(card, "No air sections", c.deflate, c.noAirSections);
        saving(card, "All three", c.deflate, c.allThree);
        saving(card, "zstd 3 instead", c.deflate, c.zstd3);
        saving(card, "zstd 19 (cold)", c.deflate, c.zstd19);
        card.statRaw("Regenerate virgin", Card.color(Card.GOOD, "-" + Card.percent((double) c.virginCompressed / c.deflate)) + Card.color(Card.DIM, " (costs worldgen CPU)"));
        if (layout.fileBytes > 0) {
            card.statRaw("Container w/o sectors", Card.color(Card.GOOD, "-" + Card.percent((double) layout.wasted() / layout.fileBytes)) + Card.color(Card.DIM, " of the .mca files"));
        }
        card.note("Savings are measured by recompressing the sampled chunks.");
        card.send(sender);
    }

    private static void report(final CommandSender sender, final Path server) throws IOException {
        final StringBuilder out = new StringBuilder("DreamServer disk report\n\n");
        long total = 0;
        for (final DiskAnalyzer.Entry e : DiskAnalyzer.topLevel(server)) {
            total += e.bytes();
            out.append(String.format(Locale.ROOT, "%-40s %12s%n", e.name(), Card.bytes(e.bytes())));
        }
        out.append(String.format(Locale.ROOT, "%-40s %12s%n%n", "TOTAL", Card.bytes(total)));
        for (final DiskAnalyzer.WorldFolders w : DiskAnalyzer.worlds(server)) {
            final Path world = server.resolve(w.world());
            out.append("== ").append(w.world()).append(" (").append(Card.bytes(w.total())).append(")\n");
            for (final DiskAnalyzer.Entry e : w.parts()) out.append(String.format(Locale.ROOT, "  %-30s %12s%n", e.name(), Card.bytes(e.bytes())));
            for (final String kind : new String[] {"region", "entities", "poi"}) {
                final DiskAnalyzer.Layout l = DiskAnalyzer.layout(world, kind);
                if (l.files == 0) continue;
                out.append(String.format(Locale.ROOT, "  [%s] files=%d chunks=%d size=%s useful=%s padding=%s free=%s wasted=%s compression=%s oversized=%d%n",
                    kind, l.files, l.chunks, Card.bytes(l.fileBytes), Card.bytes(l.payloadBytes), Card.bytes(l.paddingBytes), Card.bytes(l.freeSectorBytes),
                    Card.percent(l.fileBytes == 0 ? 0 : (double) l.wasted() / l.fileBytes), l.compression, l.externalChunks));
            }
            final DiskAnalyzer.Content c = DiskAnalyzer.content(world, 2000);
            if (c.chunks > 0) {
                out.append(String.format(Locale.ROOT, "  chunks sampled=%d avgRaw=%s avgDeflate=%s virgin=%s airSections=%s%n", c.chunks,
                    Card.bytes(c.rawBytes / c.chunks), Card.bytes(c.deflate / c.chunks), Card.percent((double) c.virgin / c.chunks),
                    Card.percent(c.sections == 0 ? 0 : (double) c.airSections / c.sections)));
                out.append("  fields: ").append(c.fields).append('\n');
                out.append("  section fields: ").append(c.sectionFields).append('\n');
                out.append(String.format(Locale.ROOT, "  savings vs deflate: noLight=%s noHeightmaps=%s noAir=%s all=%s zstd3=%s zstd19=%s virginRegen=%s%n%n",
                    pct(c.deflate, c.noLight), pct(c.deflate, c.noHeightmaps), pct(c.deflate, c.noAirSections), pct(c.deflate, c.allThree),
                    pct(c.deflate, c.zstd3), pct(c.deflate, c.zstd19), Card.percent((double) c.virginCompressed / c.deflate)));
            }
        }
        final Path file = server.resolve("disk-report.txt");
        Files.writeString(file, out.toString());
        Card.of(A, "item/writable_book", "Disk report ready", "all worlds")
            .section("Report").stat("File", file.getFileName().toString(), Card.WHITE).stat("Server size", Card.bytes(total))
            .note("Open disk-report.txt in the server folder.")
            .send(sender);
    }

    private static void help(final CommandSender sender) {
        Card.of(A, "item/chest_minecart", "Disk analysis", "dreamserver storage")
            .description("Shows where the disk space goes and how much each storage technique would save. Read only.")
            .controls(
                "/dream disk", "Server folder overview", "/dream disk",
                "/dream disk world <world>", "Region files and waste", "/dream disk world ",
                "/dream disk chunks <world> [n]", "Chunk content and savings", "/dream disk chunks ",
                "/dream disk report", "Full report to a file", "/dream disk report")
            .send(sender);
    }

    // ------------------------------------------------------------------ helpers

    private static void weights(final Card card, final Map<String, Long> fields, final long total, final int top) {
        fields.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(top).forEach(e ->
            card.raw(Card.bar((double) e.getValue() / total, A) + " <" + Card.WHITE + ">" + Card.esc(e.getKey())
                + " <" + Card.VALUE + ">" + Card.percent((double) e.getValue() / total)));
    }

    private static void saving(final Card card, final String label, final long base, final long variant) {
        final double fraction = base == 0 ? 0 : 1.0 - (double) variant / base;
        card.statRaw(label, Card.color(fraction > 0.005 ? Card.GOOD : fraction < -0.005 ? Card.BAD : Card.VALUE,
            (fraction >= 0 ? "-" : "+") + Card.percent(Math.abs(fraction))));
    }

    private static String pct(final long base, final long variant) {
        return Card.percent(base == 0 ? 0 : 1.0 - (double) variant / base);
    }

    private static String formatCounts(final Map<String, Long> counts) {
        final List<String> parts = new ArrayList<>();
        counts.forEach((k, v) -> parts.add(k + " " + v));
        return parts.isEmpty() ? "-" : String.join(" • ", parts);
    }

    private static Path world(final CommandSender sender, final Path server, final String name) {
        final String chosen = name != null ? name : sender instanceof org.bukkit.entity.Player p ? p.getWorld().getName() : Bukkit.getWorlds().get(0).getName();
        final World loaded = Bukkit.getWorld(chosen);
        final Path folder = loaded != null ? loaded.getWorldFolder().toPath() : server.resolve(chosen);
        if (!Files.isRegularFile(folder.resolve("level.dat")) && !Files.isDirectory(folder)) {
            Card.error(sender, "World folder " + chosen + " not found.");
            return null;
        }
        return folder.toAbsolutePath().normalize();
    }

    private static int parse(final String value) {
        try {
            return Math.max(50, Math.min(50000, Integer.parseInt(value)));
        } catch (final NumberFormatException ex) {
            return 2000;
        }
    }

    private interface IoTask {
        void run() throws IOException;
    }

    private static void async(final CommandSender sender, final String what, final IoTask task) {
        Card.line(sender, Card.DIM, "item/clock_00", what + "...");
        final Thread thread = new Thread(() -> {
            try {
                task.run();
            } catch (final Throwable ex) {
                Card.error(sender, "Disk analysis failed: " + ex.getMessage());
            }
        }, "DreamServer disk analysis");
        thread.setDaemon(true);
        thread.start();
    }

    static List<String> complete(final String[] args) {
        if (args.length == 2) return ACTIONS;
        if (args.length == 3 && (args[1].equalsIgnoreCase("world") || args[1].equalsIgnoreCase("chunks"))) {
            return Bukkit.getWorlds().stream().map(World::getName).toList();
        }
        return List.of();
    }
}
