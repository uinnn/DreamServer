package com.dreamserver.storage;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdDictDecompress;
import com.github.luben.zstd.ZstdDictTrainer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * zstd dictionaries for region compression. Every compressed chunk records the id of the dictionary it used,
 * so new dictionaries can be trained at any time and old chunks stay readable as long as their dictionary file exists.
 *
 * <p>Dictionaries live in {@code zstd-dictionaries/<id>.dict} in the server folder and are also copied into each
 * world folder ({@code <world>/dreamserver/zstd-dictionaries/}) so a world can be moved to another server.</p>
 */
public final class ZstdDictionaries {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    /** 32 KiB: measured on real chunks, larger dictionaries compress no better and are slower (see OPTIMIZATIONS.md). */
    public static final int DEFAULT_DICT_SIZE = 32 * 1024;
    public static final Path GLOBAL_DIR = Path.of("zstd-dictionaries");
    public static final String WORLD_SUBDIR = "dreamserver/zstd-dictionaries";

    private static final Map<Long, byte[]> RAW = new ConcurrentHashMap<>();
    private static final Map<Long, ZstdDictDecompress> DECOMPRESS = new ConcurrentHashMap<>();
    private static volatile long activeId;

    private ZstdDictionaries() {
    }

    /** Trains a dictionary from chunk samples, keeping the sample budget at ~100x the dictionary size. */
    public static byte[] train(final List<byte[]> samples, final int dictSize) {
        long total = 0;
        for (final byte[] s : samples) total += s.length;
        final int budget = (int) Math.min(Integer.MAX_VALUE - 64, Math.min(total, 100L * dictSize));
        final ZstdDictTrainer trainer = new ZstdDictTrainer(budget, dictSize);
        // take samples evenly across the list so every region/world contributes
        final double step = total <= budget ? 1.0 : (double) total / budget;
        double next = 0;
        for (int i = 0; i < samples.size(); i++) {
            if (i < next) continue;
            if (!trainer.addSample(samples.get(i))) break;
            next = i + step;
        }
        return trainer.trainSamples();
    }

    public static synchronized long register(final byte[] dictionary) {
        final long id = Zstd.getDictIdFromDict(dictionary);
        if (id != 0 && !RAW.containsKey(id)) {
            RAW.put(id, dictionary);
            DECOMPRESS.put(id, new ZstdDictDecompress(dictionary));
        }
        return id;
    }

    public static byte @Nullable [] raw(final long id) {
        return RAW.get(id);
    }

    public static @Nullable ZstdDictDecompress forDecompression(final long id) {
        return DECOMPRESS.get(id);
    }

    /** Dictionary used for new writes (0 = none). */
    public static long activeId() {
        return activeId;
    }

    public static void setActive(final long id) {
        activeId = id;
    }

    /** Loads every *.dict in a folder; returns the id of the newest file, or 0. */
    public static long loadFolder(final Path folder) {
        if (!Files.isDirectory(folder)) {
            return 0;
        }
        long newest = 0;
        long newestTime = Long.MIN_VALUE;
        try (Stream<Path> files = Files.list(folder)) {
            for (final Path file : files.filter(p -> p.getFileName().toString().endsWith(".dict")).sorted(Comparator.naturalOrder()).toList()) {
                try {
                    final long id = register(Files.readAllBytes(file));
                    final long time = Files.getLastModifiedTime(file).toMillis();
                    if (id != 0 && time >= newestTime) {
                        newest = id;
                        newestTime = time;
                    }
                } catch (final IOException | RuntimeException ex) {
                    LOGGER.warn("Could not load zstd dictionary {}", file, ex);
                }
            }
        } catch (final IOException ex) {
            LOGGER.warn("Could not list {}", folder, ex);
        }
        return newest;
    }

    /** Saves a dictionary to the server folder and to the given world folders. */
    public static void save(final byte[] dictionary, final List<Path> worldFolders) throws IOException {
        final long id = register(dictionary);
        final String name = Long.toUnsignedString(id) + ".dict";
        Files.createDirectories(GLOBAL_DIR);
        Files.write(GLOBAL_DIR.resolve(name), dictionary);
        for (final Path world : worldFolders) {
            final Path dir = world.resolve(WORLD_SUBDIR);
            Files.createDirectories(dir);
            Files.write(dir.resolve(name), dictionary);
        }
    }

    public static int loadedCount() {
        return RAW.size();
    }
}
