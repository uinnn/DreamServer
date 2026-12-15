package com.dreamserver.util;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * One reusable {@link LongOpenHashSet} per thread for short-lived scratch sets in hot paths.
 * Re-entrant use is safe: if the thread's set is already taken, a fresh set is returned.
 * Always pair {@link #acquire()} with {@link #release(LongOpenHashSet)} in a finally block.
 */
public final class ReusableLongSets {

    private static final int TRIM_ABOVE = 1024;
    private static final ThreadLocal<LongOpenHashSet> SLOT = ThreadLocal.withInitial(LongOpenHashSet::new);

    private ReusableLongSets() {
    }

    public static LongOpenHashSet acquire() {
        final LongOpenHashSet set = SLOT.get();
        if (set == null) {
            return new LongOpenHashSet();
        }
        SLOT.set(null);
        return set;
    }

    public static void release(final LongOpenHashSet set) {
        if (set.size() > TRIM_ABOVE) {
            set.clear();
            set.trim();
        } else {
            set.clear();
        }
        SLOT.set(set);
    }
}
