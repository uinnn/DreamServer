package com.dreamserver.world;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The same places as when all of them are searched at the start. */
@Normal
class StructureRingsTest {

    private static final int COUNT = 128;

    private static StructureRings rings(final Random random, final List<ChunkPos> places, final AtomicInteger searches) {
        final StructureRings rings = new StructureRings(Runnable::run);
        for (int i = 0; i < COUNT; i++) {
            final int x = random.nextInt(-300, 300);
            final int z = random.nextInt(-300, 300);
            // as findBiomeHorizontal: up to 28 quarters of a chunk from the middle of the chunk, or nothing
            final int blockX = (x << 4) + 8 + 4 * random.nextInt(-28, 29);
            final int blockZ = (z << 4) + 8 + 4 * random.nextInt(-28, 29);
            final ChunkPos better = random.nextInt(5) == 0 ? null : new ChunkPos(blockX >> 4, blockZ >> 4);
            places.add(better == null ? new ChunkPos(x, z) : better);
            rings.add(x, z, () -> {
                searches.incrementAndGet();
                return better;
            });
        }
        return rings;
    }

    @Test
    void containsTheSameChunks() {
        final List<ChunkPos> places = new ArrayList<>();
        final AtomicInteger searches = new AtomicInteger();
        final StructureRings rings = rings(new Random(1), places, searches);
        final Set<ChunkPos> expected = new HashSet<>(places);
        assertTrue(!rings.contains(10_000, 10_000) && searches.get() == 0, "far from all places nothing is searched");
        for (int x = -320; x <= 320; x++) {
            for (int z = -320; z <= 320; z++) assertEquals(expected.contains(new ChunkPos(x, z)), rings.contains(x, z));
        }
        assertEquals(COUNT, searches.get(), "each place is searched once");
        assertEquals(places, rings.all());
    }

    @Test
    void nearestIsTheSame() {
        int searched = 0;
        for (int seed = 0; seed < 300; seed++) {
            final Random random = new Random(seed);
            final List<ChunkPos> places = new ArrayList<>();
            final AtomicInteger searches = new AtomicInteger();
            final StructureRings rings = rings(random, places, searches);
            final int blockX = random.nextInt(-5000, 5000);
            final int blockZ = random.nextInt(-5000, 5000);
            final int refuse = seed % 3 == 0 ? 2 : Integer.MAX_VALUE;
            ChunkPos best = null;
            double closest = Double.MAX_VALUE;
            for (final ChunkPos at : places) { // the loop of the game
                final double dx = (at.x() << 4) + 8 - blockX;
                final double dz = (at.z() << 4) + 8 - blockZ;
                if ((best == null || dx * dx + dz * dz < closest) && Math.floorMod(at.x(), refuse) != 1) {
                    best = at;
                    closest = dx * dx + dz * dz;
                }
            }
            assertEquals(best, rings.nearest(blockX, blockZ, at -> Math.floorMod(at.x(), refuse) != 1));
            searched += searches.get();
        }
        assertTrue(searched < 300 * COUNT / 4, "searched " + searched);
    }
}
