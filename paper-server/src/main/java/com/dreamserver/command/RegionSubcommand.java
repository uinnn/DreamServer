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
                sender.sendMessage("Region compression: " + (selected == RegionFileVersion.VERSION_ZSTD ? "zstd" : selected == RegionFileVersion.VERSION_DEFLATE ? "deflate" : "id " + selected.getId())
                    + " (server.properties region-file-compression)");
                sender.sendMessage(" fast deflate: " + GlobalSettings.INSTANCE.fastDeflate + ", level " + GlobalSettings.INSTANCE.deflateLevel
                    + ", native: " + RegionCodecs.nativeDeflateVariant());
                sender.sendMessage(" zstd level " + GlobalSettings.INSTANCE.zstdLevel + ", dictionaries loaded: " + ZstdDictionaries.loadedCount()
                    + ", active: " + (ZstdDictionaries.activeId() == 0 ? "none" : Long.toUnsignedString(ZstdDictionaries.activeId())));
            }
            case "bench" -> bench(sender, amount);
            case "train" -> {
                final List<Path> worlds = new ArrayList<>();
                for (final World world : Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
                if (RegionStorage.trainAsync(worlds, amount, sender::sendMessage)) {
                    sender.sendMessage("Training a zstd dictionary from up to " + amount + " chunks in the background...");
                }
            }
            default -> sender.sendMessage("Usage: /dream region <info|bench [chunks]|train [chunks]>");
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
        sender.sendMessage("Region benchmark: reading up to " + amount + " chunks from disk in the background...");
        final Thread thread = new Thread(() -> {
            try {
                final List<byte[]> chunks = new ArrayList<>();
                for (final Path world : worlds) {
                    if (chunks.size() >= amount) break;
                    chunks.addAll(RegionBenchmark.loadChunks(world, amount - chunks.size()));
                }
                if (chunks.size() < 50) {
                    sender.sendMessage("Only " + chunks.size() + " chunks found on disk. Explore or pre-generate more, then run again.");
                    return;
                }
                final List<RegionBenchmark.Result> results = RegionBenchmark.run(chunks, level, sender::sendMessage);
                final StringBuilder report = new StringBuilder();
                report.append(String.format(Locale.ROOT, "%-42s %9s %8s %12s %12s%n", "codec", "MiB", "ratio", "compress us", "decompress us"));
                for (final RegionBenchmark.Result r : results) {
                    report.append(String.format(Locale.ROOT, "%-42s %9.2f %8.2f %12.1f %12.1f%n", r.name(), r.compressedBytes() / 1048576.0, r.ratio(), r.compressMicros(), r.decompressMicros()));
                }
                report.append(String.format(Locale.ROOT, "%d chunks measured, %.2f MiB uncompressed. Times are per chunk; NBT row: write / parse.%n",
                    results.get(0).chunks(), results.get(0).rawBytes() / 1048576.0));
                final Path out = Path.of("region-benchmark.txt");
                Files.writeString(out, report.toString());
                for (final String line : report.toString().split("\n")) sender.sendMessage(line);
                sender.sendMessage("Saved to " + out.toAbsolutePath());
            } catch (final Throwable ex) {
                sender.sendMessage("Region benchmark failed: " + ex);
            }
        }, "DreamServer region benchmark");
        thread.setDaemon(true);
        thread.start();
    }
}
