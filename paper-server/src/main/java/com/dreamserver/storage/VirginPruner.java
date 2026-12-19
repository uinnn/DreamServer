package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Optional pruning of never-visited chunks, at startup before worlds load. A chunk is pruned when it is fully
 * generated, players spent at most max-inhabited-ticks near it, it is outside the spawn radius, and all 8 neighbours
 * are also virgin or not generated (so no kept chunk borders it: no seams). It is removed from region, entities and
 * poi together; the server generates it again from the seed when someone gets close.
 */
public final class VirginPruner {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final byte VIRGIN = 1;
    private static final byte VISITED = 2;

    private VirginPruner() {
    }

    public static void runOnStartup(final Path server) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (!s.pruneVirginEnabled) return;
        final long deadline = System.nanoTime() + Math.max(1, s.pruneVirginMaxSeconds) * 1_000_000_000L;
        try (Stream<Path> worlds = Files.list(server)) {
            for (final Path world : worlds.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).toList()) {
                ZstdDictionaries.loadFolder(world.resolve(ZstdDictionaries.WORLD_SUBDIR));
                final long[] spawn = spawnChunk(world);
                final List<Path> regionDirs;
                try (Stream<Path> walk = Files.walk(world)) {
                    regionDirs = walk.filter(p -> Files.isDirectory(p) && p.getFileName().toString().equals("region")).toList();
                }
                for (final Path regionDir : regionDirs) {
                    if (System.nanoTime() > deadline) {
                        LOGGER.info("[prune-virgin] time budget used; the rest is done on the next start");
                        return;
                    }
                    pruneDimension(regionDir, spawn, s);
                }
            }
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("[prune-virgin] failed; files that were not finished are unchanged", ex);
        }
    }

    private static void pruneDimension(final Path regionDir, final long[] spawn, final GlobalSettings s) throws IOException {
        // pass 1: classify every chunk of the dimension
        final Long2ByteOpenHashMap state = new Long2ByteOpenHashMap();
        final List<Path> files = regionFiles(regionDir);
        for (final Path file : files) {
            final int[] rxz = regionCoords(file);
            final byte[][] payloads = readPayloads(file);
            for (int i = 0; i < 1024; i++) {
                if (payloads[i] == null) continue;
                final long key = key(rxz[0] * 32 + (i & 31), rxz[1] * 32 + (i >>> 5));
                state.put(key, isVirgin(payloads[i], s.pruneVirginMaxInhabitedTicks) ? VIRGIN : VISITED);
            }
        }
        // pass 2: virgin chunks whose neighbours are all virgin or absent, outside the spawn radius
        final LongOpenHashSet prune = new LongOpenHashSet();
        final int radius = Math.max(0, s.pruneVirginKeepSpawnRadius);
        final List<com.dreamserver.world.PregenArea> kept = com.dreamserver.world.PregenArea.keptAreas(regionDir.getParent()); // generated ahead on purpose
        for (final var entry : state.long2ByteEntrySet()) {
            if (entry.getByteValue() != VIRGIN) continue;
            final int x = (int) entry.getLongKey();
            final int z = (int) (entry.getLongKey() >>> 32);
            if (Math.abs(x - spawn[0]) <= radius && Math.abs(z - spawn[1]) <= radius) continue;
            if (kept.stream().anyMatch(area -> area.contains(x, z))) continue;
            boolean ok = true;
            for (int dx = -1; dx <= 1 && ok; dx++) {
                for (int dz = -1; dz <= 1 && ok; dz++) {
                    if (state.get(key(x + dx, z + dz)) == VISITED) ok = false;
                }
            }
            if (ok) prune.add(entry.getLongKey());
        }
        if (prune.isEmpty()) return;
        // pass 3: remove them from region, entities and poi together
        long before = 0, after = 0;
        final Path dimension = regionDir.getParent();
        for (final String kind : new String[] {"region", "entities", "poi"}) {
            final Path dir = dimension.resolve(kind);
            if (!Files.isDirectory(dir)) continue;
            for (final Path file : regionFiles(dir)) {
                final int[] rxz = regionCoords(file);
                final boolean[] remove = new boolean[1024];
                boolean any = false;
                for (int i = 0; i < 1024; i++) {
                    if (prune.contains(key(rxz[0] * 32 + (i & 31), rxz[1] * 32 + (i >>> 5)))) {
                        remove[i] = true;
                        any = true;
                    }
                }
                if (!any) continue;
                before += Files.size(file);
                removeChunks(file, remove);
                after += Files.exists(file) ? Files.size(file) : 0;
            }
        }
        LOGGER.info("[prune-virgin] {}: pruned {} of {} chunks ({} KiB -> {} KiB); they regenerate from the seed when visited",
            dimension.getFileName(), prune.size(), state.size(), before / 1024, after / 1024);
    }

    static boolean isVirgin(final byte[] payload, final long maxInhabited) {
        final byte[] raw = RegionCodecs.decompressAny(payload[0] & 0x7F, java.util.Arrays.copyOfRange(payload, 1, payload.length));
        if (raw == null) return false; // unreadable: never prune
        try {
            final CompoundTag tag = NbtIo.read(new DataInputStream(new ByteArrayInputStream(raw)), NbtAccounter.unlimitedHeap());
            final String status = tag.getStringOr("Status", tag.getStringOr("status", ""));
            if (!tag.getCompoundOrEmpty("ChunkBukkitValues").isEmpty()) return false; // a plugin keeps something here
            return status.endsWith("full") && tag.getLongOr("InhabitedTime", Long.MAX_VALUE) <= maxInhabited;
        } catch (final IOException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ file access (.mca and .dreg)

    private static byte[][] readPayloads(final Path file) throws IOException {
        if (file.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)) {
            final byte[][] out = new byte[1024][];
            try (DreamRegionContainer container = new DreamRegionContainer(file, false)) {
                for (int i = 0; i < 1024; i++) out[i] = container.read(i);
            }
            return out;
        }
        return DreamRegionStorage.readAnvil(file);
    }

    private static void removeChunks(final Path file, final boolean[] remove) throws IOException {
        if (file.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)) {
            try (DreamRegionContainer container = new DreamRegionContainer(file, false)) {
                for (int i = 0; i < 1024; i++) if (remove[i]) container.delete(i);
                container.compact();
            }
            return;
        }
        // .mca: clear the header entries, then rewrite the file compactly so the space is really freed
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            for (int i = 0; i < 1024; i++) {
                if (!remove[i]) continue;
                raf.seek(i * 4L);
                raf.writeInt(0);
                raf.seek(4096 + i * 4L);
                raf.writeInt(0);
            }
        }
        final Path dreg = file.resolveSibling(file.getFileName() + ".prune" + DreamRegionContainer.EXTENSION);
        final Path back = file.resolveSibling(file.getFileName() + ".pruned");
        DreamRegionStorage.anvilToDream(file, dreg); // copies the remaining chunks (and verifies them)
        DreamRegionStorage.dreamToAnvil(dreg, back);
        Files.move(back, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static List<Path> regionFiles(final Path dir) throws IOException {
        final List<Path> out = new ArrayList<>();
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(p -> {
                final String n = p.getFileName().toString();
                return n.startsWith("r.") && (n.endsWith(".mca") || n.endsWith(DreamRegionContainer.EXTENSION));
            }).forEach(out::add);
        }
        return out;
    }

    private static int[] regionCoords(final Path file) {
        final String[] parts = file.getFileName().toString().split("\\.");
        return new int[] {Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static long key(final int x, final int z) {
        return (x & 0xFFFFFFFFL) | ((long) z << 32);
    }

    /** World spawn in chunk coordinates, from level.dat; (0, 0) when unknown. */
    private static long[] spawnChunk(final Path world) {
        try {
            final CompoundTag level = NbtIo.readCompressed(world.resolve("level.dat"), NbtAccounter.unlimitedHeap());
            final CompoundTag data = level.getCompoundOrEmpty("Data");
            final CompoundTag spawn = data.getCompoundOrEmpty("spawn");
            final int[] pos = spawn.getIntArray("pos").orElse(null);
            if (pos != null && pos.length >= 3) return new long[] {pos[0] >> 4, pos[2] >> 4};
            return new long[] {data.getIntOr("SpawnX", 0) >> 4, data.getIntOr("SpawnZ", 0) >> 4};
        } catch (final IOException | RuntimeException ex) {
            return new long[] {0, 0};
        }
    }
}
