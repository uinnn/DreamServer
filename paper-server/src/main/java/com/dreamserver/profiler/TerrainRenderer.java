package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/**
 * Draws the loaded chunks with the colours of the map item (one byte per block column: map colour and shade), so the
 * heat map can show the real terrain. Chunks may only be read on the server thread: the report writer asks for a few
 * at a time, between ticks, and gives up after a while if the server has no time for it.
 */
final class TerrainRenderer {

    private static final int MAX_CHUNKS = 4096; // per world
    private static final int BATCH = 6;
    private static final long DEADLINE_NANOS = 20_000_000_000L;

    /** World name -> chunk key (x in the low half, z in the high half) -> 256 packed map colours, rows from north to south. */
    private final Map<ServerLevel, Long2ObjectOpenHashMap<byte[]>> worlds = new java.util.LinkedHashMap<>();

    /** Called by the writer thread; null when nothing could be drawn. */
    static @Nullable TerrainRenderer render(final ServerTimings timings) {
        final MinecraftServer server = MinecraftServer.getServer();
        final TerrainRenderer out = new TerrainRenderer();
        final long deadline = System.nanoTime() + DEADLINE_NANOS;
        try {
            for (final Map.Entry<ServerLevel, ServerTimings.WorldTimings> entry : timings.worlds.entrySet()) {
                final ServerLevel level = entry.getKey();
                final Long2ObjectOpenHashMap<byte[]> chunks = new Long2ObjectOpenHashMap<>();
                out.worlds.put(level, chunks);
                // most expensive chunks first, then whatever else is loaded
                final List<Map.Entry<Long, ServerTimings.ChunkStat>> hot = new ArrayList<>();
                ServerTimings.chunks(entry.getValue()).long2ObjectEntrySet().forEach(e -> hot.add(Map.entry(e.getLongKey(), e.getValue())));
                hot.sort((a, b) -> Long.compare(b.getValue().total(), a.getValue().total()));
                final LongOpenHashSet seen = new LongOpenHashSet();
                final LongArrayList order = new LongArrayList();
                for (final Map.Entry<Long, ServerTimings.ChunkStat> e : hot) if (seen.add(e.getKey().longValue())) order.add(e.getKey().longValue());
                final CompletableFuture<long[]> loaded = new CompletableFuture<>();
                server.execute(() -> {
                    final LongArrayList keys = new LongArrayList();
                    for (final org.bukkit.Chunk chunk : level.getWorld().getLoadedChunks()) keys.add(((long) chunk.getZ() << 32) | (chunk.getX() & 0xFFFFFFFFL));
                    loaded.complete(keys.toLongArray());
                });
                for (final long key : loaded.get(left(deadline), TimeUnit.NANOSECONDS)) if (seen.add(key)) order.add(key);

                final int count = Math.min(MAX_CHUNKS, order.size());
                for (int i = 0; i < count; i += BATCH) {
                    final int from = i;
                    final int to = Math.min(count, i + BATCH);
                    final CompletableFuture<Void> done = new CompletableFuture<>();
                    server.execute(() -> {
                        try {
                            for (int k = from; k < to; k++) {
                                final byte[] colours = draw(level, (int) order.getLong(k), (int) (order.getLong(k) >> 32));
                                if (colours != null) chunks.put(order.getLong(k), colours);
                            }
                            done.complete(null);
                        } catch (final RuntimeException ex) {
                            done.completeExceptionally(ex);
                        }
                    });
                    done.get(left(deadline), TimeUnit.NANOSECONDS);
                }
            }
        } catch (final java.util.concurrent.TimeoutException ex) {
            LoggerFactory.getLogger("DreamProfiler").info("The server was too busy to draw the whole terrain; the map of this report is incomplete");
            return out.copy(); // a late batch may still be writing
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (final java.util.concurrent.ExecutionException ex) {
            LoggerFactory.getLogger("DreamProfiler").warn("Could not draw the terrain", ex);
            return null;
        }
        return out;
    }

    private static long left(final long deadline) {
        return Math.max(1, deadline - System.nanoTime());
    }

    private @Nullable TerrainRenderer copy() {
        try {
            Thread.sleep(500);
            final TerrainRenderer out = new TerrainRenderer();
            this.worlds.forEach((level, chunks) -> out.worlds.put(level, chunks.clone()));
            return out;
        } catch (final InterruptedException | RuntimeException ex) {
            return null;
        }
    }

    private static byte @Nullable [] draw(final ServerLevel level, final int chunkX, final int chunkZ) {
        final LevelChunk chunk = level.getChunkIfLoaded(chunkX, chunkZ);
        if (chunk == null) return null;
        final LevelChunk north = level.getChunkIfLoaded(chunkX, chunkZ - 1);
        final byte[] out = new byte[256];
        final boolean ceiling = level.dimensionType().hasCeiling();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = 0; x < 16; x++) {
            final int blockX = (chunkX << 4) + x;
            int previous = Integer.MIN_VALUE;
            if (north != null) previous = surface(level, north, pos.set(blockX, 0, (chunkZ << 4) - 1), ceiling);
            for (int z = 0; z < 16; z++) {
                final int blockZ = (chunkZ << 4) + z;
                final int y = surface(level, chunk, pos.set(blockX, 0, blockZ), ceiling);
                if (previous == Integer.MIN_VALUE) previous = y;
                if (y < level.getMinY()) { // nothing but air (the void)
                    previous = y;
                    continue;
                }
                pos.setY(y);
                BlockState state = chunk.getBlockState(pos);
                int depth = 0;
                final FluidState fluid = state.getFluidState();
                if (!fluid.isEmpty()) {
                    if (!state.isFaceSturdy(level, pos, Direction.UP)) state = fluid.createLegacyBlock();
                    for (int below = y - 1; below > level.getMinY() && depth < 12; below--, depth++) {
                        if (chunk.getBlockState(pos.setY(below)).getFluidState().isEmpty()) break;
                    }
                    pos.setY(y);
                }
                final MapColor colour = state.getMapColor(level, pos);
                final int checker = blockX + blockZ & 1;
                final MapColor.Brightness shade;
                if (colour == MapColor.WATER) {
                    final double diff = depth * 0.1 + checker * 0.2;
                    shade = diff < 0.5 ? MapColor.Brightness.HIGH : diff > 0.9 ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
                } else {
                    final double diff = (y - previous) * 0.8 + (checker - 0.5) * 0.4;
                    shade = diff > 0.6 ? MapColor.Brightness.HIGH : diff < -0.6 ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
                }
                out[z << 4 | x] = colour.getPackedId(shade);
                previous = y;
            }
        }
        return out;
    }

    /** Highest block that a map shows, below the minimum height when there is none. Under a roof (nether), the floor of the top cave. */
    private static int surface(final ServerLevel level, final LevelChunk chunk, final BlockPos.MutableBlockPos pos, final boolean ceiling) {
        final int bottom = level.getMinY();
        int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ());
        if (ceiling) {
            y = Math.min(y, bottom + level.dimensionType().logicalHeight() - 2);
            final int top = y;
            while (y > bottom && !chunk.getBlockState(pos.setY(y)).isAir()) y--;
            if (y <= bottom) return top; // solid all the way down
        }
        while (y >= bottom && chunk.getBlockState(pos.setY(y)).getMapColor(level, pos) == MapColor.NONE) y--;
        return y;
    }

    void write(final JsonWriter w) throws IOException {
        w.name("terrain").beginObject();
        w.name("palette").beginArray();
        for (int i = 0; i < 256; i++) w.value(MapColor.getColorFromPackedId(i) & 0xFFFFFF);
        w.endArray();
        w.name("worlds").beginArray();
        for (final Map.Entry<ServerLevel, Long2ObjectOpenHashMap<byte[]>> world : this.worlds.entrySet()) {
            w.beginObject();
            w.name("name").value(world.getKey().getWorld().getName());
            w.name("chunks").beginArray();
            for (final var chunk : world.getValue().long2ObjectEntrySet()) {
                w.beginArray().value((int) chunk.getLongKey()).value((int) (chunk.getLongKey() >> 32))
                    .value(Base64.getEncoder().encodeToString(chunk.getValue())).endArray();
            }
            w.endArray();
            w.endObject();
        }
        w.endArray();
        w.endObject();
    }
}
