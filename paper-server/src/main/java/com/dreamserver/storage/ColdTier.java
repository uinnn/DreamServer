package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cold tier: at startup, before worlds load, .dreg regions that were not written for a while get every chunk
 * recompressed as zstd at a high level (with the active dictionary). zstd decompresses at the same speed whatever
 * the level, so loading cold chunks costs the same while the files shrink. A header flag remembers that a file is
 * cold; any later write clears it.
 */
public final class ColdTier {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");

    private ColdTier() {
    }

    public static void runOnStartup(final Path server) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (!s.coldTierEnabled) return;
        if (!DreamRegionStorage.enabled()) {
            LOGGER.warn("[cold-tier] needs storage.container: dream; skipped");
            return;
        }
        final long idleMillis = Math.max(0, s.coldTierIdleHours) * 3_600_000L;
        final long deadline = System.nanoTime() + Math.max(1, s.coldTierMaxSeconds) * 1_000_000_000L;
        final long now = System.currentTimeMillis();
        try {
            final List<Path> candidates = new ArrayList<>();
            try (Stream<Path> worlds = Files.list(server)) {
                for (final Path world : worlds.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).toList()) {
                    ZstdDictionaries.loadFolder(world.resolve(ZstdDictionaries.WORLD_SUBDIR)); // read chunks that use them
                    try (Stream<Path> walk = Files.walk(world)) {
                        walk.filter(p -> p.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)).filter(p -> {
                            try {
                                return now - Files.getLastModifiedTime(p).toMillis() >= idleMillis;
                            } catch (final IOException ex) {
                                return false;
                            }
                        }).forEach(candidates::add);
                    }
                }
            }
            // oldest first: they are the least likely to be touched again
            candidates.sort(Comparator.comparingLong(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (final IOException ex) {
                    return Long.MAX_VALUE;
                }
            }));
            int files = 0, chunks = 0, skipped = 0;
            long before = 0, after = 0;
            for (final Path file : candidates) {
                if (System.nanoTime() > deadline) {
                    skipped = candidates.size() - files;
                    break;
                }
                final long size = Files.size(file);
                final int done = recompress(file, s.coldTierLevel);
                if (done < 0) continue; // already cold
                files++;
                chunks += done;
                before += size;
                after += Files.size(file);
            }
            if (files > 0 || skipped > 0) {
                LOGGER.info("[cold-tier] {} idle region files ({} chunks) recompressed at zstd {}: {} KiB -> {} KiB{}", files, chunks,
                    s.coldTierLevel, before / 1024, after / 1024, skipped > 0 ? "; " + skipped + " left for the next start" : "");
            }
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("[cold-tier] failed; files that were not finished are unchanged and still load", ex);
        }
    }

    /** Returns the chunks recompressed, or -1 when the file is already cold. */
    static int recompress(final Path file, final int level) throws IOException {
        try (DreamRegionContainer container = new DreamRegionContainer(file, false)) {
            if (container.isCold()) return -1;
            int count = 0;
            for (int i = 0; i < 1024; i++) {
                final byte[] payload = container.read(i);
                if (payload == null || payload.length < 2) continue;
                if (payload[0] == LucidChunks.PAYLOAD_TYPE) {
                    final byte[] cold = LucidChunks.recompress(payload, level);
                    if (cold == null) LOGGER.warn("[cold-tier] chunk {} of {} did not round-trip; kept unchanged", i, file);
                    else if (cold.length < payload.length) {
                        container.write(i, cold);
                        count++;
                    }
                    continue;
                }
                final byte[] raw = RegionCodecs.decompressAny(payload[0] & 0x7F, java.util.Arrays.copyOfRange(payload, 1, payload.length));
                if (raw == null) continue; // unreadable chunk: keep it as is
                final ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length / 6 + 64);
                bytes.write(127);
                final DataOutputStream out = new DataOutputStream(bytes);
                out.writeUTF(ZstdRegionCodec.NAME);
                out.write(ZstdRegionCodec.compressFrame(raw, level));
                final byte[] cold = bytes.toByteArray();
                // never replace a chunk unless the new copy decodes to exactly the same data
                final byte[] check = RegionCodecs.decompressAny(127, java.util.Arrays.copyOfRange(cold, 1, cold.length));
                if (check == null || !java.util.Arrays.equals(check, raw)) {
                    LOGGER.warn("[cold-tier] chunk {} of {} did not round-trip; kept unchanged", i, file);
                    continue;
                }
                if (cold.length < payload.length) {
                    container.write(i, cold);
                    count++;
                }
            }
            container.compact();
            container.markCold();
            return count;
        }
    }
}
