package com.dreamserver.profiler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The last minutes of per-second data for the live page. Written by the server thread, read by the viewer's threads.
 * Rows have the columns of {@link SecondSeries}, with column 0 replaced by the wall clock in milliseconds.
 */
final class LiveStats {

    static final String[] COLUMNS = {"t", "tps", "msptAvg", "msptMax", "heapUsed", "heapCommitted", "cpuProcess", "cpuMachine", "players", "entities", "chunks"};
    private static final int KEEP = 600;

    record Row(long seq, double[] values) {
    }

    private final ArrayDeque<Row> rows = new ArrayDeque<>();
    private long seq;
    private volatile long lastTick = System.nanoTime();

    void ticked(final long end) {
        this.lastTick = end;
    }

    synchronized void add(final double[] row) {
        final double[] copy = java.util.Arrays.copyOf(row, COLUMNS.length);
        copy[0] = System.currentTimeMillis();
        this.rows.addLast(new Row(++this.seq, copy));
        if (this.rows.size() > KEEP) this.rows.removeFirst();
    }

    /** Rows newer than {@code after} (0 = all kept). */
    synchronized List<Row> since(final long after) {
        final List<Row> out = new ArrayList<>();
        for (final Row row : this.rows) if (row.seq > after) out.add(row);
        return out;
    }

    long millisSinceTick() {
        return Math.max(0, System.nanoTime() - this.lastTick) / 1_000_000L;
    }
}
