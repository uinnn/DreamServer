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

    static final List<String> ACTIONS = List.of("info", "bench", "train");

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
