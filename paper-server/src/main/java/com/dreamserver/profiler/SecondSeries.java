package com.dreamserver.profiler;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.jspecify.annotations.Nullable;

/** Turns ticks into one row per second: TPS, MSPT, heap, CPU, players, entities, chunks. Server thread only. */
final class SecondSeries {

    static final int TPS = 1;
    static final int GC_PAUSE = 11;
    /** Longer gaps between two ticks mean the server was paused (no players), not lagging: lag shows inside ticks. */
    private static final long PAUSE_NANOS = 1_000_000_000L;

    /** Last values delivered by jdk.CPULoad. */
    volatile double cpuJvm;
    volatile double cpuMachine;

    private long secondStart;
    private long lastEnd;
    private int ticks;
    private long nanos;
    private long max;
    private long lastCpuTime = -1;
    private long lastCpuWall;

    SecondSeries(final long now) {
        this.secondStart = now;
        this.lastEnd = now;
    }

    /** Adds a tick; returns the finished row (column 0 = raw nanoTime, column 11 = 0) once per second, else null. */
    double @Nullable [] tick(final long start, final long end) {
        if (start - this.lastEnd > PAUSE_NANOS) {
            this.reset(start);
        }
        this.lastEnd = end;
        final long dt = end - start;
        this.ticks++;
        this.nanos += dt;
        this.max = Math.max(this.max, dt);
        if (end - this.secondStart < 1_000_000_000L) return null;

        final MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        int entities = 0;
        int chunks = 0;
        for (final World world : Bukkit.getWorlds()) {
            entities += world.getEntityCount();
            chunks += world.getChunkCount();
        }
        final double[] row = {
            end,                                              // 0 nanoTime (made relative by the owner)
            this.ticks / ((end - this.secondStart) / 1e9),    // 1 TPS
            this.nanos / 1e6 / this.ticks,                    // 2 MSPT avg
            this.max / 1e6,                                   // 3 MSPT max
            heap.getUsed(),                                   // 4 heap used
            heap.getCommitted(),                              // 5 heap committed
            this.cpu(true),                                   // 6 CPU process (0..1)
            this.cpu(false),                                  // 7 CPU machine (0..1)
            Bukkit.getOnlinePlayers().size(),                 // 8 players
            entities,                                         // 9 entities
            chunks,                                           // 10 loaded chunks
            0                                                 // 11 GC pause ms (filled by the owner)
        };
        this.reset(end);
        return row;
    }

    private void reset(final long now) {
        this.secondStart = now;
        this.ticks = 0;
        this.nanos = 0;
        this.max = 0;
    }

    /**
     * jdk.CPULoad and the OS bean both read Windows performance counters, which are broken on some machines (they
     * return -1). The process load is then computed from the process CPU time; the machine load is reported as -1
     * (unknown).
     */
    private double cpu(final boolean process) {
        final double jfr = process ? this.cpuJvm : this.cpuMachine;
        if (jfr > 0) return jfr;
        if (!(ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)) return -1;
        final double value = process ? os.getProcessCpuLoad() : os.getCpuLoad();
        if (value >= 0 || !process) return value < 0 ? -1 : value;
        final long cpuTime = os.getProcessCpuTime();
        final long wall = System.nanoTime();
        double load = -1;
        if (this.lastCpuTime >= 0 && cpuTime >= 0 && wall > this.lastCpuWall) {
            load = Math.min(1, (cpuTime - this.lastCpuTime) / (double) (wall - this.lastCpuWall) / Runtime.getRuntime().availableProcessors());
        }
        this.lastCpuTime = cpuTime;
        this.lastCpuWall = wall;
        return load;
    }
}
