package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.bukkit.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Startup wiring for region compression: dictionary loading, selection and automatic training. */
public final class RegionStorage {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static volatile boolean autoTrainChecked;
    private static volatile boolean training;

    private RegionStorage() {
    }

    /** Server folder dictionaries; called when dream.yml is (re)loaded. */
    public static void loadGlobal() {
        final long newest = ZstdDictionaries.loadFolder(ZstdDictionaries.GLOBAL_DIR);
        selectActive(newest);
    }

    /** Runs storage.convert-on-startup once, before any world is loaded. */
    public static void convertOnStartup() {
        DreamRegionStorage.convertAllOnStartup(Path.of(".")); // storage.container: anvil <-> dream
        VirginPruner.runOnStartup(Path.of(".")); // storage.prune-virgin (before the cold tier: no point recompressing pruned chunks)
        ColdTier.runOnStartup(Path.of(".")); // storage.cold-tier
        final String target = GlobalSettings.INSTANCE.convertOnStartup.trim().toLowerCase(java.util.Locale.ROOT);
        if (target.equals("none") || target.isEmpty()) {
            return;
        }
        final RegionConverter.Target to = switch (target) {
            case "zstd" -> RegionConverter.Target.ZSTD;
            case "deflate" -> RegionConverter.Target.DEFLATE;
            default -> null;
        };
        if (to == null) {
            LOGGER.warn("storage.convert-on-startup: use none, deflate or zstd (got '{}')", target);
            return;
        }
        LOGGER.info("[convert] converting region files to {} (storage.convert-on-startup); set it back to none afterwards", to);
        try {
            RegionConverter.convertAll(Path.of("."), to, Math.max(1, Math.min(9, GlobalSettings.INSTANCE.deflateLevel)));
        } catch (final Exception ex) {
            LOGGER.error("[convert] region conversion failed; files that were not finished keep their old compression", ex);
        }
    }

    /** Dictionaries shipped inside a world folder; called when a world is created. */
    public static void loadWorld(final ServerLevel level) {
        final long newest = ZstdDictionaries.loadFolder(worldFolder(level).resolve(ZstdDictionaries.WORLD_SUBDIR));
        if (ZstdDictionaries.activeId() == 0) {
            selectActive(newest);
        }
    }

    static Path worldFolder(final ServerLevel level) {
        return level.getWorld().getWorldFolder().toPath();
    }

    private static void selectActive(final long newest) {
        final String choice = GlobalSettings.INSTANCE.zstdDictionary.trim();
        if (choice.equalsIgnoreCase("none")) {
            ZstdDictionaries.setActive(0);
        } else if (choice.equalsIgnoreCase("auto")) {
            if (newest != 0) ZstdDictionaries.setActive(newest);
        } else {
            try {
                final long id = Long.parseUnsignedLong(choice);
                if (ZstdDictionaries.raw(id) != null) {
                    ZstdDictionaries.setActive(id);
                } else {
                    LOGGER.warn("storage.zstd-dictionary: dictionary {} not found in {}", choice, ZstdDictionaries.GLOBAL_DIR);
                }
            } catch (final NumberFormatException ex) {
                LOGGER.warn("storage.zstd-dictionary: use auto, none or a dictionary id (got '{}')", choice);
            }
        }
    }

    public static boolean zstdSelected() {
        return RegionFileVersion.getSelected() == RegionFileVersion.VERSION_ZSTD;
    }

    /** Called once the server ticks: trains a dictionary in the background when zstd is on and none exists. */
    public static void maybeAutoTrain(final MinecraftServer server) {
        if (autoTrainChecked) {
            return;
        }
        autoTrainChecked = true;
        if (!zstdSelected()) {
            return;
        }
        LOGGER.info("Region compression: zstd level {}, dictionary {}", GlobalSettings.INSTANCE.zstdLevel,
            ZstdDictionaries.activeId() == 0 ? "none" : Long.toUnsignedString(ZstdDictionaries.activeId()));
        if (ZstdDictionaries.activeId() == 0 && GlobalSettings.INSTANCE.zstdAutoTrain && !GlobalSettings.INSTANCE.zstdDictionary.equalsIgnoreCase("none")) {
            final List<Path> worlds = new ArrayList<>();
            for (final World world : org.bukkit.Bukkit.getWorlds()) worlds.add(world.getWorldFolder().toPath());
            trainAsync(worlds, GlobalSettings.INSTANCE.zstdTrainSamples, message -> LOGGER.info("[zstd] {}", message));
        }
    }

    /** Trains a dictionary from the chunks of these worlds, saves it and makes it active. */
    public static boolean trainAsync(final List<Path> worldFolders, final int samples, final java.util.function.Consumer<String> report) {
        if (training) {
            report.accept("A dictionary is already being trained.");
            return false;
        }
        training = true;
        final Thread thread = new Thread(() -> {
            try {
                final List<byte[]> chunks = new ArrayList<>();
                for (final Path world : worldFolders) {
                    if (chunks.size() >= samples) break;
                    chunks.addAll(RegionBenchmark.loadChunks(world, samples - chunks.size(), true));
                }
                if (chunks.size() < 200) {
                    report.accept("Only " + chunks.size() + " chunks on disk; need at least 200 to train a useful dictionary. Writing zstd without a dictionary for now.");
                    return;
                }
                final long start = System.nanoTime();
                final byte[] dictionary = ZstdDictionaries.train(chunks, ZstdDictionaries.DEFAULT_DICT_SIZE);
                ZstdDictionaries.save(dictionary, worldFolders);
                final long id = ZstdDictionaries.register(dictionary);
                ZstdDictionaries.setActive(id);
                report.accept("Trained dictionary " + Long.toUnsignedString(id) + " (" + dictionary.length / 1024 + " KiB) from " + chunks.size()
                    + " chunks in " + (System.nanoTime() - start) / 1_000_000 + " ms; new chunk writes use it.");
            } catch (final Throwable ex) {
                report.accept("Dictionary training failed: " + ex);
                LOGGER.warn("zstd dictionary training failed", ex);
            } finally {
                training = false;
            }
        }, "DreamServer zstd dictionary trainer");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
        return true;
    }
}
