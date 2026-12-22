package com.dreamserver.world;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Places of structures in rings around the origin (strongholds). Each place starts at a point that only needs the seed and
 * moves to a good biome at most {@link #SEARCH} blocks away, which is the expensive part: the game looks at 3249 biomes for
 * each of 128 places, and the first chunk of a world waits for all of them. With a generator whose biomes are slow this
 * held chunk generation for a minute. Here a place looks for its biome when a chunk that could be the place asks, with the
 * same result.
 */
public final class StructureRings {

    /** How far the game looks for the biome, in blocks. */
    public static final int SEARCH = 112;
    private static final int REACH = (SEARCH >> 4) + 2; // chunks, with room for rounding

    private static final class Place {
        private final int x;
        private final int z;
        private @Nullable Supplier<@Nullable ChunkPos> search;
        private volatile @Nullable ChunkPos found;

        private Place(final int x, final int z, final Supplier<@Nullable ChunkPos> search) {
            this.x = x;
            this.z = z;
            this.search = search;
        }

        private ChunkPos get() {
            final ChunkPos known = this.found;
            return known != null ? known : this.look();
        }

        private synchronized ChunkPos look() {
            if (this.found == null) {
                final ChunkPos better = this.search.get(); // uses up a random generator: only once
                this.found = better != null ? better : new ChunkPos(this.x, this.z);
                this.search = null;
            }
            return this.found;
        }
    }

    private final List<Place> places = new ArrayList<>();
    private final Executor executor;

    public StructureRings(final Executor executor) {
        this.executor = executor;
    }

    /** A place that starts at this chunk; the search gives null when there is no better one near. */
    public void add(final int chunkX, final int chunkZ, final Supplier<@Nullable ChunkPos> search) {
        this.places.add(new Place(chunkX, chunkZ, search));
    }

    public boolean contains(final int chunkX, final int chunkZ) {
        for (final Place place : this.places) {
            if (Math.abs(place.x - chunkX) > REACH || Math.abs(place.z - chunkZ) > REACH) continue;
            final ChunkPos at = place.get();
            if (at.x() == chunkX && at.z() == chunkZ) return true;
        }
        return false;
    }

    /** Every place, in the order of the game. */
    public List<ChunkPos> all() {
        final List<CompletableFuture<ChunkPos>> missing = new ArrayList<>();
        for (final Place place : this.places) if (place.found == null) missing.add(CompletableFuture.supplyAsync(place::get, this.executor));
        missing.forEach(CompletableFuture::join);
        return this.places.stream().map(Place::get).toList();
    }

    /**
     * The accepted place nearest to a block, looking for the biome of as few places as possible. Of two places at the same
     * distance the first of the game wins, as when all are compared in order.
     */
    public @Nullable ChunkPos nearest(final int blockX, final int blockZ, final Predicate<ChunkPos> accepted) {
        final Integer[] order = new Integer[this.places.size()];
        Arrays.setAll(order, i -> i);
        final double[] least = new double[order.length]; // no nearer than this, wherever the search ends
        for (int i = 0; i < order.length; i++) {
            final double dx = Math.max(0, Math.abs(SectionPos.sectionToBlockCoord(this.places.get(i).x, 8) - blockX) - (REACH << 4));
            final double dz = Math.max(0, Math.abs(SectionPos.sectionToBlockCoord(this.places.get(i).z, 8) - blockZ) - (REACH << 4));
            least[i] = dx * dx + dz * dz;
        }
        Arrays.sort(order, (a, b) -> Double.compare(least[a], least[b]));
        ChunkPos best = null;
        double closest = Double.MAX_VALUE;
        int bestIndex = -1;
        for (final int i : order) {
            if (best != null && least[i] > closest) break;
            final ChunkPos at = this.places.get(i).get();
            final double dx = SectionPos.sectionToBlockCoord(at.x(), 8) - blockX;
            final double dz = SectionPos.sectionToBlockCoord(at.z(), 8) - blockZ;
            final double distance = dx * dx + dz * dz;
            if (best != null && (distance > closest || distance == closest && i > bestIndex)) continue;
            if (!accepted.test(at)) continue;
            best = at;
            closest = distance;
            bestIndex = i;
        }
        return best;
    }
}
