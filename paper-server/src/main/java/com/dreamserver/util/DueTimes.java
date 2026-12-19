package com.dreamserver.util;

import java.util.Arrays;

/** Keys with the time they are due, earliest first (binary heap without objects). A key may be in it more than once. */
public final class DueTimes {

    private long[] times = new long[16];
    private long[] keys = new long[16];
    private int size;

    public int size() {
        return this.size;
    }

    public void clear() {
        this.size = 0;
    }

    public boolean hasDue(final long now) {
        return this.size != 0 && this.times[0] <= now;
    }

    public long firstTime() {
        return this.times[0];
    }

    public void add(final long time, final long key) {
        if (this.size == this.times.length) {
            this.times = Arrays.copyOf(this.times, this.size * 2);
            this.keys = Arrays.copyOf(this.keys, this.size * 2);
        }
        int at = this.size++;
        while (at > 0) {
            final int parent = (at - 1) >>> 1;
            if (this.times[parent] <= time) break;
            this.times[at] = this.times[parent];
            this.keys[at] = this.keys[parent];
            at = parent;
        }
        this.times[at] = time;
        this.keys[at] = key;
    }

    /** Removes the earliest; there must be one. */
    public long pollKey() {
        final long first = this.keys[0];
        final int last = --this.size;
        final long time = this.times[last];
        final long key = this.keys[last];
        int at = 0;
        for (int child = 1; child < last; child = 2 * at + 1) {
            if (child + 1 < last && this.times[child + 1] < this.times[child]) ++child;
            if (this.times[child] >= time) break;
            this.times[at] = this.times[child];
            this.keys[at] = this.keys[child];
            at = child;
        }
        this.times[at] = time;
        this.keys[at] = key;
        return first;
    }
}
