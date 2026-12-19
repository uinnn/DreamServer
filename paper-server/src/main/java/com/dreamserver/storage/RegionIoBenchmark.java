package com.dreamserver.storage;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * Save/load timing of Anvil (.mca) versus the DreamServer container (.dreg) through the same RegionFile API the game
 * uses, with real chunks and the active compression: first write, rewrite (chunks saved again) and read from reopened
 * files, plus the resulting size. Works on a temporary folder; world files are never touched.
 */
public final class RegionIoBenchmark {

    private RegionIoBenchmark() {
    }

    public record Result(String container, int chunks, double writeMs, double rewriteMs, double readMs, long bytes) {
        public double writeUs() { return this.writeMs * 1000 / this.chunks; }
        public double rewriteUs() { return this.rewriteMs * 1000 / this.chunks; }
        public double readUs() { return this.readMs * 1000 / this.chunks; }
    }

    public static List<CompoundTag> loadTags(final List<Path> worlds, final int limit) throws IOException {
        final List<CompoundTag> tags = new ArrayList<>();
        for (final Path world : worlds) {
            if (tags.size() >= limit) break;
            for (final byte[] raw : RegionBenchmark.loadChunks(world, limit - tags.size())) {
                tags.add(NbtIo.read(new DataInputStream(new ByteArrayInputStream(raw)), NbtAccounter.unlimitedHeap()));
            }
        }
        return tags;
    }

    public static List<Result> run(final List<CompoundTag> tags, final Path scratch, final int rounds) throws IOException {
        final List<Result> results = new ArrayList<>();
        for (final boolean dream : new boolean[] {false, true}) {
            Result best = null;
            for (int round = 0; round < rounds; round++) { // first round warms the JIT; keep the fastest of the rest
                final Result r = once(tags, scratch.resolve(dream ? "dreg" : "mca"), dream);
                if (round > 0 && (best == null || r.writeMs + r.rewriteMs + r.readMs < best.writeMs + best.rewriteMs + best.readMs)) best = r;
                if (rounds == 1) best = r;
            }
            results.add(best);
        }
        deleteTree(scratch);
        return results;
    }

    private static Result once(final List<CompoundTag> tags, final Path folder, final boolean dream) throws IOException {
        deleteTree(folder);
        Files.createDirectories(folder);
        final RegionStorageInfo info = new RegionStorageInfo("dreamserver-bench", Level.OVERWORLD, "chunk");
        final long w0 = System.nanoTime();
        writeAll(tags, folder, dream, info);
        final long w1 = System.nanoTime();
        writeAll(tags, folder, dream, info);
        final long w2 = System.nanoTime();
        final Map<Long, RegionFile> open = new HashMap<>();
        int read = 0;
        try {
            for (int i = 0; i < tags.size(); i++) {
                final ChunkPos pos = position(i);
                final RegionFile file = open.computeIfAbsent(regionKey(pos), k -> openFile(folder, pos, dream, info));
                try (DataInputStream in = file.getChunkDataInputStream(pos)) {
                    if (in != null && NbtIo.read(in, NbtAccounter.unlimitedHeap()) != null) read++;
                }
            }
        } finally {
            for (final RegionFile file : open.values()) file.close();
        }
        final long r1 = System.nanoTime();
        if (read != tags.size()) throw new IOException((dream ? ".dreg" : ".mca") + " read back " + read + " of " + tags.size() + " chunks");
        long bytes;
        try (Stream<Path> files = Files.list(folder)) {
            bytes = files.mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (final IOException ex) {
                    return 0;
                }
            }).sum();
        }
        return new Result(dream ? ".dreg (DreamServer)" : ".mca (Anvil)", tags.size(), (w1 - w0) / 1e6, (w2 - w1) / 1e6, (r1 - w2) / 1e6, bytes);
    }

    private static void writeAll(final List<CompoundTag> tags, final Path folder, final boolean dream, final RegionStorageInfo info) throws IOException {
        final Map<Long, RegionFile> open = new HashMap<>();
        try {
            for (int i = 0; i < tags.size(); i++) {
                final ChunkPos pos = position(i);
                final RegionFile file = open.computeIfAbsent(regionKey(pos), k -> openFile(folder, pos, dream, info));
                try (DataOutputStream out = file.getChunkDataOutputStream(pos)) {
                    NbtIo.write(tags.get(i), out);
                }
            }
        } finally {
            for (final RegionFile file : open.values()) {
                file.flush();
                file.close();
            }
        }
    }

    private static RegionFile openFile(final Path folder, final ChunkPos pos, final boolean dream, final RegionStorageInfo info) {
        try {
            final Path mca = folder.resolve("r." + (pos.x() >> 5) + "." + (pos.z() >> 5) + ".mca");
            return dream
                ? new RegionFile(info, DreamRegionStorage.dregPath(mca), folder, false, new DreamRegionContainer(DreamRegionStorage.dregPath(mca), false))
                : new RegionFile(info, mca, folder, false);
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static ChunkPos position(final int i) {
        final int region = i >> 10;
        final int local = i & 1023;
        return new ChunkPos(region * 32 + (local & 31), local >> 5);
    }

    private static long regionKey(final ChunkPos pos) {
        return ChunkPos.pack(pos.x() >> 5, pos.z() >> 5);
    }

    private static void deleteTree(final Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (Stream<Path> walk = Files.walk(path)) {
            for (final Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
