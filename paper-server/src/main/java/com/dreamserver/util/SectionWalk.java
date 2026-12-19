package com.dreamserver.util;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;

/** Chunk sections still to be looked at, inside a box: first in, first out, each one at most once. */
public final class SectionWalk {

    /** A bit for every section of the box up to here (512 KiB); larger boxes remember only what was added. */
    private static final long MAX_BITS = 1L << 22;

    private final int lowerX, lowerY, lowerZ, upperX, upperY, upperZ;
    private final int sizeX, sizeY;
    private final long[] seenBits;
    private final LongOpenHashSet seenKeys;
    private long[] keys = new long[64];
    private int first, end;

    public SectionWalk(final int lowerX, final int lowerY, final int lowerZ, final int upperX, final int upperY, final int upperZ) {
        this.lowerX = lowerX;
        this.lowerY = lowerY;
        this.lowerZ = lowerZ;
        this.upperX = upperX;
        this.upperY = upperY;
        this.upperZ = upperZ;
        final long x = Math.max(0L, (long) upperX - lowerX + 1), y = Math.max(0L, (long) upperY - lowerY + 1), z = Math.max(0L, (long) upperZ - lowerZ + 1);
        final boolean small = x <= MAX_BITS && y <= MAX_BITS && x * y <= MAX_BITS && x * y * z <= MAX_BITS;
        this.sizeX = (int) x;
        this.sizeY = (int) y;
        this.seenBits = small ? new long[(int) ((x * y * z + 63) >>> 6)] : null;
        this.seenKeys = small ? null : new LongOpenHashSet();
    }

    /** Does nothing if the section is outside the box or was already added. */
    public void add(final int x, final int y, final int z) {
        if (x < this.lowerX || x > this.upperX || y < this.lowerY || y > this.upperY || z < this.lowerZ || z > this.upperZ) return;
        final long key = CoordinateUtils.getChunkSectionKey(x, y, z);
        if (this.seenBits != null) {
            final int index = ((z - this.lowerZ) * this.sizeX + (x - this.lowerX)) * this.sizeY + (y - this.lowerY);
            final long bit = 1L << index;
            if ((this.seenBits[index >>> 6] & bit) != 0L) return;
            this.seenBits[index >>> 6] |= bit;
        } else if (!this.seenKeys.add(key)) {
            return;
        }
        if (this.end == this.keys.length) this.keys = Arrays.copyOf(this.keys, this.end * 2);
        this.keys[this.end++] = key;
    }

    public boolean isEmpty() {
        return this.first == this.end;
    }

    /** Takes out the one that was added first; there must be one. */
    public long next() {
        return this.keys[this.first++];
    }
}
