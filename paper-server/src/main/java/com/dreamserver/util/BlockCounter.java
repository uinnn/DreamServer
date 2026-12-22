package com.dreamserver.util;

import ca.spottedleaf.moonrise.patches.block_counting.BlockCountingEntry;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;

/**
 * Counts the blocks of a section when it is created, which happens for every section of every chunk that loads. Gives the
 * same entries in the same order as looking at one block after another, but counts numbers instead of objects, takes a
 * long whose blocks are all equal at once (most of them, in terrain) and only visits the positions again when some block
 * of the section has random ticks.
 */
public final class BlockCounter {

    /** Above this a palette holds ids of the game and not its own small numbers. */
    public static final int MAX_BITS = 8;

    private BlockCounter() {
    }

    public static List<BlockCountingEntry> count(final long[] data, final int bits, final int perLong, final int size, final Palette<BlockState> palette) {
        final int[] counts = new int[1 << bits];
        final int[] order = new int[1 << bits]; // by first appearance
        final long mask = (1L << bits) - 1L;
        long ones = 0L;
        for (int i = 0; i < perLong; i++) ones |= 1L << (i * bits);

        int kinds = 0;
        if (bits == 4 && size == data.length * perLong) {
            kinds = countPairs(data, counts, order);
        } else for (int l = 0, index = 0; index < size; l++, index += perLong) {
            long value = data[l];
            final int left = size - index;
            final int first = (int) (value & mask);
            if (left >= perLong && value == first * ones) {
                if (counts[first] == 0) order[kinds++] = first;
                counts[first] += perLong;
                continue;
            }
            for (int i = Math.min(perLong, left); i > 0; i--) {
                final int id = (int) (value & mask);
                if (counts[id]++ == 0) order[kinds++] = id;
                value >>>= bits;
            }
        }

        final List<BlockCountingEntry> entries = new ArrayList<>(kinds);
        short[][] places = null;
        for (int i = 0; i < kinds; i++) {
            final int id = order[i];
            final BlockState state = palette.valueFor(id);
            ShortArrayList coords = null;
            if (state.isRandomlyTicking()) {
                if (places == null) places = new short[1 << bits][];
                places[id] = new short[counts[id]];
                coords = ShortArrayList.wrap(places[id]);
            }
            entries.add(new BlockCountingEntry(counts[id], state, coords));
        }
        if (places != null) findPlaces(data, bits, perLong, size, ones, places);
        return entries;
    }

    /** Two blocks at a time, for the palettes of up to 16 blocks that nearly every section has. */
    private static int countPairs(final long[] data, final int[] counts, final int[] order) {
        final int[] pairs = new int[256];
        int kinds = 0;
        int seen = 0;
        for (long value : data) {
            final int first = (int) (value & 0xFF);
            if (value == first * 0x0101010101010101L) {
                if (pairs[first] == 0) kinds = seen(first, seen, order, kinds);
                pairs[first] += 8;
                seen |= 1 << (first & 15) | 1 << (first >> 4);
                continue;
            }
            for (int i = 0; i < 8; i++) {
                final int pair = (int) (value & 0xFF);
                if (pairs[pair]++ == 0) {
                    kinds = seen(pair, seen, order, kinds);
                    seen |= 1 << (pair & 15) | 1 << (pair >> 4);
                }
                value >>>= 8;
            }
        }
        for (int pair = 0; pair < 256; pair++) {
            counts[pair & 15] += pairs[pair];
            counts[pair >> 4] += pairs[pair];
        }
        return kinds;
    }

    private static int seen(final int pair, final int seen, final int[] order, final int kinds) {
        int now = kinds;
        final int low = pair & 15;
        final int high = pair >> 4;
        if ((seen & 1 << low) == 0) order[now++] = low;
        if (high != low && (seen & 1 << high) == 0) order[now++] = high;
        return now;
    }

    private static void findPlaces(final long[] data, final int bits, final int perLong, final int size, final long ones, final short[][] places) {
        final long mask = (1L << bits) - 1L;
        final int[] next = new int[places.length];
        for (int l = 0, index = 0; index < size; l++, index += perLong) {
            long value = data[l];
            final int first = (int) (value & mask);
            if (places[first] == null && value == first * ones) continue;
            final int end = Math.min(size, index + perLong);
            for (int at = index; at < end; at++) {
                final int id = (int) (value & mask);
                final short[] found = places[id];
                if (found != null) found[next[id]++] = (short) at;
                value >>>= bits;
            }
        }
    }
}
