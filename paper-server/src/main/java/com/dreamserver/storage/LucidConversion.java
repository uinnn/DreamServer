package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * When a world loads (registries ready, no chunk loaded yet): with chunk-format nbt, Lucid chunks are converted back
 * to NBT so the world opens anywhere; with lucid, the data version of existing Lucid chunks is checked and startup
 * stops if it does not match (block ids change between Minecraft versions). NBT chunks become Lucid as they are saved.
 */
public final class LucidConversion {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");

    private LucidConversion() {
    }

    public static void onWorldLoad(final ServerLevel level) {
        if (!DreamRegionStorage.enabled()) return;
        final boolean lucid = GlobalSettings.INSTANCE.chunkFormat.trim().equalsIgnoreCase("lucid");
        final Path region = level.getWorld().getWorldFolder().toPath().resolve("region");
        if (!Files.isDirectory(region)) return;
        final Path flag = level.getWorld().getWorldFolder().toPath().resolve(FLAG);
        final boolean full = lucid && Files.exists(flag);
        int converted = 0;
        int skipped = 0;
        try (Stream<Path> files = Files.list(region)) {
            for (final Path file : files.filter(p -> p.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)).toList()) {
                try (DreamRegionContainer container = new DreamRegionContainer(file, false)) {
                    for (int i = 0; i < 1024; i++) {
                        final byte[] payload = container.read(i);
                        if (payload == null) continue;
                        if (payload[0] != LucidChunks.PAYLOAD_TYPE) {
                            if (!full) continue;
                            final byte[] lucidPayload = LucidChunks.fromNbtPayload(payload, level.getChunkSource().chunkMap::upgradeChunkTag); // null: not a full chunk or an older data version
                            if (lucidPayload == null) { skipped++; continue; }
                            container.write(i, lucidPayload);
                            converted++;
                            continue;
                        }
                        if (lucid) {
                            LucidChunks.decode(payload, true); // throws on a data version mismatch: stop before anything is overwritten
                            if (full) continue;
                            break; // one chunk per file is enough for the version check
                        }
                        container.write(i, LucidChunks.toNbtPayload(payload));
                        converted++;
                    }
                }
            }
        } catch (final Exception ex) {
            throw new IllegalStateException("[lucid] " + ex.getMessage() + " (world " + level.getWorld().getName() + ")", ex);
        }
        if (full) {
            try { Files.deleteIfExists(flag); } catch (final java.io.IOException ignored) { }
            LOGGER.info("[lucid] {}: {} chunks converted to Lucid, {} left as NBT (not fully generated, they convert when saved)", level.getWorld().getName(), converted, skipped);
        } else if (converted > 0) LOGGER.info("[lucid] {}: {} chunks converted back to NBT", level.getWorld().getName(), converted);
    }

    private static final String FLAG = "dream-lucid-convert";

    /** Marks a world for a full NBT -> Lucid conversion on the next start. */
    public static boolean schedule(final Path worldFolder) {
        try {
            Files.writeString(worldFolder.resolve(FLAG), "lucid\n");
            return true;
        } catch (final java.io.IOException ex) {
            return false;
        }
    }
}
