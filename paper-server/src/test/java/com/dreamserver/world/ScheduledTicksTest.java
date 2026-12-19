package com.dreamserver.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scheduled ticks run at the same time and in the same order as when every chunk is looked at on every tick. */
@Normal
class ScheduledTicksTest {

    private static final int SIDE = 6;

    @Test
    void sameOrderAsLookingAtEveryChunk() {
        int ran = 0;
        for (int seed = 0; seed < 60; ++seed) ran += this.play(new Random(seed), seed % 3 == 0 ? 5 : 65536);
        assertTrue(ran > 10_000, "only " + ran);
    }

    private int play(final Random random, final int maxPerTick) {
        final boolean[] ticking = new boolean[SIDE * SIDE];
        final Map<Integer, LevelChunkTicks<String>> loaded = new HashMap<>();
        final Map<Integer, LevelChunkTicks<String>> unloaded = new HashMap<>();
        final Map<Integer, PriorityQueue<ScheduledTick<String>>> model = new HashMap<>();
        final LevelTicks<String> ticks = new LevelTicks<>(key -> ticking[ChunkPos.getX(key) * SIDE + ChunkPos.getZ(key)]);
        for (int chunk = 0; chunk < SIDE * SIDE; ++chunk) {
            unloaded.put(chunk, new LevelChunkTicks<>());
            model.put(chunk, new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        }
        long now = 100;
        long order = 0;
        int ran = 0;
        for (int step = 0; step < 1500; ++step) {
            now += random.nextInt(200) == 0 ? random.nextInt(60) - 20 : 1; // plugins can change the time of the world
            for (int i = random.nextInt(4); i > 0; --i) {
                final int chunk = random.nextInt(SIDE * SIDE);
                final ChunkPos pos = new ChunkPos(chunk / SIDE, chunk % SIDE);
                switch (random.nextInt(12)) {
                    case 0 -> ticking[chunk] = !ticking[chunk];
                    case 1 -> {
                        if (loaded.containsKey(chunk)) {
                            unloaded.put(chunk, loaded.remove(chunk));
                            ticks.removeContainer(pos);
                        }
                    }
                    case 2, 3 -> {
                        if (unloaded.containsKey(chunk)) {
                            loaded.put(chunk, unloaded.remove(chunk));
                            ticks.addContainer(pos, loaded.get(chunk));
                        }
                    }
                    case 4 -> {
                        if (random.nextInt(4) != 0 || !loaded.containsKey(chunk)) continue;
                        final BoundingBox area = new BoundingBox(pos.getMinBlockX(), 0, pos.getMinBlockZ(), pos.getMinBlockX() + 7, 10, pos.getMaxBlockZ());
                        ticks.clearArea(area);
                        model.get(chunk).removeIf(tick -> area.isInside(tick.pos()));
                    }
                    default -> {
                        if (!loaded.containsKey(chunk)) continue;
                        final BlockPos block = new BlockPos(pos.getMinBlockX() + random.nextInt(16), 5, pos.getMinBlockZ() + random.nextInt(16));
                        if (ticks.hasScheduledTick(block, "a")) continue;
                        final long delay = random.nextInt(8) == 0 ? random.nextInt(400) : random.nextInt(12);
                        final ScheduledTick<String> tick = new ScheduledTick<>("a", block, now + delay, TickPriority.values()[random.nextInt(7)], order++);
                        ticks.schedule(tick);
                        model.get(chunk).add(tick);
                    }
                }
            }
            final List<BlockPos> expected = new ArrayList<>();
            while (expected.size() < maxPerTick) {
                PriorityQueue<ScheduledTick<String>> next = null;
                for (final int chunk : loaded.keySet()) {
                    final PriorityQueue<ScheduledTick<String>> queue = model.get(chunk);
                    if (!ticking[chunk] || queue.isEmpty() || queue.peek().triggerTick() > now) continue;
                    if (next == null || ScheduledTick.INTRA_TICK_DRAIN_ORDER.compare(queue.peek(), next.peek()) < 0) next = queue;
                }
                if (next == null) break;
                expected.add(next.poll().pos());
            }
            final List<BlockPos> actual = new ArrayList<>();
            ticks.tick(now, maxPerTick, (pos, type) -> actual.add(pos));
            assertEquals(expected, actual, "step " + step);
            ran += actual.size();
        }
        return ran;
    }
}
