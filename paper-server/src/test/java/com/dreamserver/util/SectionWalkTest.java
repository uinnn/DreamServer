package com.dreamserver.util;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Searches look at the same sections, in the same order, as with the queue and the hash set of Moonrise. */
@Normal
class SectionWalkTest {

    @Test
    void sameOrderAsMoonrise() {
        final Random random = new Random(4);
        for (int round = 0; round < 400; ++round) {
            final int size = round == 0 ? 90 : random.nextInt(7); // the first box is too large for a bit set
            final int x = random.nextInt(2000) - 1000, y = random.nextInt(24) - 4, z = random.nextInt(2000) - 1000;
            final int[] box = {x - random.nextInt(size + 1), round == 0 ? -70 : -4, z - random.nextInt(size + 1), x + size, round == 0 ? 70 : 19, z + size};
            final double reach = round == 0 ? 30 * 30 : random.nextInt(120) + 1;

            final LongArrayList expected = new LongArrayList();
            final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
            final LongOpenHashSet seen = new LongOpenHashSet();
            queue.enqueue(CoordinateUtils.getChunkSectionKey(x, y, z));
            seen.add(CoordinateUtils.getChunkSectionKey(x, y, z));
            while (!queue.isEmpty()) {
                final long key = queue.dequeueLong();
                final int sx = CoordinateUtils.getChunkSectionX(key), sy = CoordinateUtils.getChunkSectionY(key), sz = CoordinateUtils.getChunkSectionZ(key);
                if (sx < box[0] || sx > box[3] || sy < box[1] || sy > box[4] || sz < box[2] || sz > box[5]) continue;
                if (distance(sx - x, sy - y, sz - z) > reach) continue;
                expected.add(key);
                forNeighbours(sx, sy, sz, (nx, ny, nz) -> {
                    final long next = CoordinateUtils.getChunkSectionKey(nx, ny, nz);
                    if (seen.add(next)) queue.enqueue(next);
                });
            }

            final LongArrayList actual = new LongArrayList();
            final SectionWalk walk = new SectionWalk(box[0], box[1], box[2], box[3], box[4], box[5]);
            walk.add(x, y, z);
            while (!walk.isEmpty()) {
                final long key = walk.next();
                final int sx = CoordinateUtils.getChunkSectionX(key), sy = CoordinateUtils.getChunkSectionY(key), sz = CoordinateUtils.getChunkSectionZ(key);
                if (distance(sx - x, sy - y, sz - z) > reach) continue;
                actual.add(key);
                forNeighbours(sx, sy, sz, walk::add);
            }
            assertEquals(expected, actual);
        }
    }

    private static double distance(final int x, final int y, final int z) {
        return x * x + y * y + z * z;
    }

    private static void forNeighbours(final int x, final int y, final int z, final Visitor visitor) {
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                for (int dy = -1; dy <= 1; ++dy) {
                    if ((dx & 1) + (dy & 1) + (dz & 1) == 1) visitor.visit(x + dx, y + dy, z + dz);
                }
            }
        }
    }

    private interface Visitor {
        void visit(int x, int y, int z);
    }
}
