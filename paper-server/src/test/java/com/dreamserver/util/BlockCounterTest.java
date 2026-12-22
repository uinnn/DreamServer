package com.dreamserver.util;

import ca.spottedleaf.moonrise.patches.block_counting.BlockCountingEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The same blocks, counts and places in the same order as looking at one block after another. */
@AllFeatures
class BlockCounterTest {

    @Test
    void sameAsOneByOne() {
        final int[] bitsSeen = new int[33];
        for (int seed = 0; seed < 600; seed++) {
            final Random random = new Random(seed);
            final int kinds = 2 + random.nextInt(new int[] {3, 15, 30, 100, 250}[seed % 5]);
            final BlockState[] states = new BlockState[kinds];
            for (int i = 0; i < kinds; i++) {
                states[i] = random.nextInt(4) == 0 ? Blocks.GRASS_BLOCK.defaultBlockState() : Block.stateById(random.nextInt(8000));
            }
            final PalettedContainer<BlockState> blocks = new PalettedContainer<>(states[0], Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), null);
            for (int i = 0; i < 4096; ) { // runs, as in terrain
                final BlockState state = states[random.nextInt(kinds)];
                for (int left = 1 + random.nextInt(seed % 2 == 0 ? 3 : 200); left > 0 && i < 4096; left--, i++) blocks.set(i & 15, i >> 8, i >> 4 & 15, state);
            }
            if (!(blocks.data.storage() instanceof SimpleBitStorage storage) || storage.getBits() > BlockCounter.MAX_BITS) continue;
            bitsSeen[storage.getBits()]++;
            final Palette<BlockState> palette = blocks.data.palette();

            final Map<BlockState, List<Short>> expected = new LinkedHashMap<>();
            for (int i = 0; i < 4096; i++) expected.computeIfAbsent(palette.valueFor(storage.get(i)), s -> new ArrayList<>()).add((short) i);

            final List<BlockCountingEntry> counted = BlockCounter.count(storage.getRaw(), storage.getBits(), 64 / storage.getBits(), 4096, palette);
            assertEquals(new ArrayList<>(expected.keySet()), counted.stream().map(entry -> entry.state).toList());
            for (final BlockCountingEntry entry : counted) {
                assertEquals(expected.get(entry.state).size(), entry.count);
                assertEquals(entry.state.isRandomlyTicking(), entry.coords != null);
                if (entry.coords != null) assertEquals(expected.get(entry.state), new ArrayList<>(entry.coords));
            }
        }
        for (final int bits : new int[] {4, 5, 6, 7}) assertTrue(bitsSeen[bits] > 10, bits + " bits: " + bitsSeen[bits]);
    }
}
