package com.dreamserver.command;

import com.dreamserver.storage.RegionBenchmark;
import com.dreamserver.storage.RegionCodecs;
import com.dreamserver.storage.RegionStorage;
import com.dreamserver.storage.ZstdDictionaries;
import com.dreamserver.template.GlobalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import com.dreamserver.ui.Card;

/** /dream region info|bench [chunks]|train [chunks] */
final class RegionSubcommand {

    static final List<String> ACTIONS = List.of("info", "bench", "iobench", "lucidbench", "convert", "train");

    private RegionSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        final int amount = args.length > 2 ? parse(args[2], 4000) : 4000;
        switch (action) {
            case "info" -> {
                final RegionFileVersion selected = RegionFileVersion.getSelected();
                final String codec = selected == RegionFileVersion.VERSION_ZSTD ? "zstd" : selected == RegionFileVersion.VERSION_DEFLATE ? "deflate" : "id " + selected.getId();
                final long dict = ZstdDictionaries.activeId();
                Card.of(Card.STORAGE, "item/emerald", "Region compression", "world storage")
                    .section("Format")
                    .stat("Codec", codec, Card.WHITE)
                    .stat("Readable by Paper", codec.equals("zstd") ? "no (convert back first)" : "yes", codec.equals("zstd") ? Card.WARN : Card.GOOD)
                    .section("Deflate")
                    .statRaw("Fast deflate", Card.bool(GlobalSettings.INSTANCE.fastDeflate))
                    .stat("Level", GlobalSettings.INSTANCE.deflateLevel)
                    .stat("Native", RegionCodecs.nativeDeflateVariant())
                    .section("Zstd")
                    .stat("Level", GlobalSettings.INSTANCE.zstdLevel)
                    .stat("Dictionary", dict == 0 ? "none" : Long.toUnsignedString(dict), dict == 0 ? Card.WARN : Card.GOOD)
                    .stat("Loaded dictionaries", ZstdDictionaries.loadedCount())
                    .controls(
                        "/dream region bench [n]", "Compare codecs on real chunks", "/dream region bench ",
                        "/dream region train [n]", "Train a new dictionary", "/dream region train ")
                    .send(sender);
            }
            case "bench" -> bench(sender, amount);
            case "iobench" -> ioBench(sender, args.length > 2 ? parse(args[2], 3000) : 3000);
            case "convert" -> convert(sender, args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "");
            case "lucidbench" -> lucidBench(sender, args.length > 2 ? parse(args[2], 2000) : 2000);
            case "train" -> {
                final List<Path> worlds = new ArrayList<>();
                for (final World world : Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
                if (RegionStorage.trainAsync(worlds, amount, message -> Card.line(sender, Card.STORAGE, "item/emerald", message))) {
                    Card.line(sender, Card.DIM, "item/clock_00", "Training a zstd dictionary from up to " + amount + " chunks...");
                }
            }
            default -> Card.error(sender, "Usage: /dream region <info|bench [chunks]|train [chunks]>");
        }
    }

    /** Schedules a whole-world conversion for the next start: chunks are not converted while the server uses them. */
    private static void convert(final CommandSender sender, final String target) {
        final String configured = GlobalSettings.INSTANCE.chunkFormat.trim().toLowerCase(Locale.ROOT);
        if (!target.equals("lucid") && !target.equals("nbt")) {
            Card.error(sender, "Usage: /dream region convert <lucid|nbt>");
            return;
        }
        if (!com.dreamserver.storage.DreamRegionStorage.enabled()) {
            Card.error(sender, "Lucid needs storage.container: dream in dream.yml.");
            return;
        }
        if (!target.equals(configured)) {
            Card.error(sender, "Set storage.chunk-format: " + target + " in dream.yml first (now: " + configured + "), then run this again.");
            return;
        }
        int worlds = 0;
        for (final World world : Bukkit.getWorlds()) {
            if (com.dreamserver.storage.LucidConversion.schedule(world.getWorldFolder().toPath())) worlds++;
        }
        Card.of(Card.STORAGE, "item/emerald", "Chunk conversion", "lucid format")
            .section("Scheduled")
            .stat("Target", target, Card.WHITE)
            .stat("Worlds", worlds)
            .stat("When", "next start", Card.WARN)
            .description(target.equals("lucid")
                ? "Every saved chunk becomes Lucid on the next start, before any chunk loads."
                : "Lucid chunks already return to NBT on every start; this only confirms it.")
            .send(sender);
    }

    private static void ioBench(final CommandSender sender, final int amount) {
        final List<Path> worlds = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
        Card.line(sender, Card.DIM, "item/clock_00", "Save/load benchmark: " + amount + " real chunks, .mca vs .dreg...");
        final Thread thread = new Thread(() -> {
            try {
                final List<net.minecraft.nbt.CompoundTag> tags = com.dreamserver.storage.RegionIoBenchmark.loadTags(worlds, amount);
                if (tags.size() < 50) {
                    Card.error(sender, "Only " + tags.size() + " chunks on disk. Explore or pre-generate more first.");
                    return;
                }
                final List<com.dreamserver.storage.RegionIoBenchmark.Result> results =
                    com.dreamserver.storage.RegionIoBenchmark.run(tags, Path.of("dreamserver-iobench"), 3);
                final var anvil = results.get(0);
                final var dream = results.get(1);
                final Card card = Card.of(Card.STORAGE, "item/emerald", "Save / load benchmark", tags.size() + " real chunks • " + codecName());
                for (final var r : results) {
                    card.section(r.container())
                        .stat("First save", String.format(Locale.ROOT, "%.0f us/chunk", r.writeUs()))
                        .stat("Save again", String.format(Locale.ROOT, "%.0f us/chunk", r.rewriteUs()))
                        .stat("Load", String.format(Locale.ROOT, "%.0f us/chunk", r.readUs()))
                        .stat("Size", com.dreamserver.ui.Card.bytes(r.bytes()));
                }
                card.section("Dream vs Anvil")
                    .statRaw("First save", delta(anvil.writeMs(), dream.writeMs()))
                    .statRaw("Save again", delta(anvil.rewriteMs(), dream.rewriteMs()))
                    .statRaw("Load", delta(anvil.readMs(), dream.readMs()))
                    .statRaw("Size", delta(anvil.bytes(), dream.bytes()));
                card.note("Same RegionFile API as the game; best of 2 runs after warm-up.");
                card.send(sender);
                final String report = String.format(Locale.ROOT, "%s%n%s%n", anvil, dream);
                Files.writeString(Path.of("region-iobench.txt"), report);
            } catch (final Throwable ex) {
                Card.error(sender, "Save/load benchmark failed: " + ex);
            }
        }, "DreamServer region IO benchmark");
        thread.setDaemon(true);
        thread.start();
    }

    private static void lucidBench(final CommandSender sender, final int amount) {
        final List<Path> worlds = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
        final net.minecraft.server.level.ServerLevel level = ((org.bukkit.craftbukkit.CraftWorld) Bukkit.getWorlds().get(0)).getHandle();
        Card.line(sender, Card.DIM, "item/clock_00", "Lucid prototype: " + amount + " real chunks, NBT vs Lucid...");
        final Thread thread = new Thread(() -> {
            try {
                final var tags = com.dreamserver.storage.RegionIoBenchmark.loadTags(worlds, amount).stream()
                    .filter(t -> t.getStringOr("Status", t.getStringOr("status", "")).endsWith("full")).toList();
                final var results = com.dreamserver.storage.LucidBenchmark.run(level, tags);
                final var nbt = results.get(0);
                final var lucid = results.get(1);
                final Card card = Card.of(Card.STORAGE, "item/emerald", "Lucid prototype", tags.size() + " real chunks");
                for (final var r : results) {
                    card.section(r.name())
                        .stat("Save (encode)", String.format(Locale.ROOT, "%.0f us/chunk", r.encodeUs()))
                        .stat("Load (decode)", String.format(Locale.ROOT, "%.0f us/chunk", r.decodeUs()))
                        .stat("Size raw", Card.bytes(r.rawBytes()))
                        .stat("Size zstd 3", Card.bytes(r.zstdBytes()));
                }
                card.section("Lucid vs NBT")
                    .stat("Save", String.format(Locale.ROOT, "%.1fx faster", nbt.encodeUs() / lucid.encodeUs()), Card.GOOD)
                    .stat("Load", String.format(Locale.ROOT, "%.1fx faster", nbt.decodeUs() / lucid.decodeUs()), Card.GOOD)
                    .statRaw("Disk (zstd)", delta(nbt.zstdBytes(), lucid.zstdBytes()));
                card.note("Round trip verified: Lucid gives back the same chunk.");
                card.send(sender);
                Files.writeString(Path.of("lucid-bench.txt"), results.toString());
            } catch (final Throwable ex) {
                Card.error(sender, "Lucid benchmark failed: " + ex);
            }
        }, "DreamServer Lucid benchmark");
        thread.setDaemon(true);
        thread.start();
    }

    private static String codecName() {
        final RegionFileVersion selected = RegionFileVersion.getSelected();
        return selected == RegionFileVersion.VERSION_ZSTD ? "zstd" : selected == RegionFileVersion.VERSION_DEFLATE ? "deflate" : "id " + selected.getId();
    }

    /** "-34% (faster)" in green when the second value is lower. */
    private static String delta(final double base, final double value) {
        final double change = base == 0 ? 0 : (value - base) / base;
        return Card.color(change <= -0.03 ? Card.GOOD : change >= 0.03 ? Card.BAD : Card.VALUE,
            String.format(Locale.ROOT, "%+.0f%%", change * 100));
    }

    private static int parse(final String value, final int fallback) {
        try {
            return Math.max(100, Integer.parseInt(value));
        } catch (final NumberFormatException ex) {
            return fallback;
        }
    }

    private static void bench(final CommandSender sender, final int amount) {
        final List<Path> worlds = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
        final int level = Math.max(1, Math.min(9, GlobalSettings.INSTANCE.deflateLevel));
        Card.line(sender, Card.DIM, "item/clock_00", "Region benchmark: reading up to " + amount + " chunks...");
        final Thread thread = new Thread(() -> {
            try {
                final List<byte[]> chunks = new ArrayList<>();
                for (final Path world : worlds) {
                    if (chunks.size() >= amount) break;
                    chunks.addAll(RegionBenchmark.loadChunks(world, amount - chunks.size()));
                }
                if (chunks.size() < 50) {
                    Card.error(sender, "Only " + chunks.size() + " chunks on disk. Explore or pre-generate more first.");
                    return;
                }
                final List<RegionBenchmark.Result> results = RegionBenchmark.run(chunks, level, message -> {
                    if (!message.startsWith("Measuring")) Card.line(sender, Card.DIM, "item/clock_00", message);
                });
                final StringBuilder report = new StringBuilder();
                report.append(String.format(Locale.ROOT, "%-42s %9s %8s %12s %12s%n", "codec", "MiB", "ratio", "compress us", "decompress us"));
                for (final RegionBenchmark.Result r : results) {
                    report.append(String.format(Locale.ROOT, "%-42s %9.2f %8.2f %12.1f %12.1f%n", r.name(), r.compressedBytes() / 1048576.0, r.ratio(), r.compressMicros(), r.decompressMicros()));
                }
                report.append(String.format(Locale.ROOT, "%d chunks measured, %.2f MiB uncompressed. Times are per chunk; NBT row: write / parse.%n",
                    results.get(0).chunks(), results.get(0).rawBytes() / 1048576.0));
                final Path out = Path.of("region-benchmark.txt");
                Files.writeString(out, report.toString());
                final RegionBenchmark.Result base = results.get(0);
                final Card card = Card.of(Card.STORAGE, "item/emerald", "Region benchmark", base.chunks() + " real chunks");
                card.section("Per chunk (size • save • load)");
                for (final RegionBenchmark.Result r : results) {
                    if (r.name().startsWith("(") || r.name().contains("KiB")) continue;
                    final double size = (double) r.compressedBytes() / base.compressedBytes();
                    final double speed = base.compressMicros() / Math.max(0.001, r.compressMicros());
                    card.raw("<" + Card.WHITE + ">" + Card.esc(r.name()) + " <" + Card.DIM + ">➞ "
                        + Card.color(size <= 1.0 ? Card.GOOD : Card.BAD, String.format(Locale.ROOT, "%.0f%%", size * 100)) + " <" + Card.DIM + ">• "
                        + Card.color(speed >= 1 ? Card.GOOD : Card.BAD, String.format(Locale.ROOT, "%.0fus", r.compressMicros())) + " <" + Card.DIM + ">• "
                        + Card.color(Card.VALUE, String.format(Locale.ROOT, "%.0fus", r.decompressMicros())));
                }
                card.note("Size relative to vanilla deflate. Full table: " + out.getFileName());
                card.send(sender);
            } catch (final Throwable ex) {
                Card.error(sender, "Region benchmark failed: " + ex.getMessage());
            }
        }, "DreamServer region benchmark");
        thread.setDaemon(true);
        thread.start();
    }
}
