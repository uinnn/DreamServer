package com.dreamserver.profiler;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;
import org.bukkit.Bukkit;
import org.bukkit.World;

/**
 * One profiling run. JFR delivers CPU samples, allocations, GC and lock events on its own thread; the server thread
 * reports every tick and, once per second, a snapshot of the server. Everything is aggregated as it arrives, so the
 * memory used does not grow with the number of samples (only the tick and per-second series grow, a few bytes each).
 */
final class ProfilerSession {

    private static final Pattern DIGITS = Pattern.compile("\\d+");
    static final String SERVER_THREAD = "Server thread";

    final long startMillis = System.currentTimeMillis();
    final long startNanos = System.nanoTime();
    final String startedBy;
    final long maxNanos;
    final int intervalMillis;
    private final RecordingStream stream;

    // CPU samples (JFR thread)
    final List<String> frames = new ArrayList<>();
    private final Object2IntOpenHashMap<String> frameIds = new Object2IntOpenHashMap<>();
    final Map<String, CallTree> trees = new HashMap<>();
    private final int[] stackBuffer = new int[1024];
    // allocations, locks, GC, CPU (JFR thread)
    final Object2LongOpenHashMap<String> allocatedByClass = new Object2LongOpenHashMap<>();
    final Object2LongOpenHashMap<String> allocatedByThread = new Object2LongOpenHashMap<>();
    final Map<String, long[]> locks = new HashMap<>(); // class -> {count, total nanos, max nanos}
    final List<double[]> gcs = new ArrayList<>(); // {offset ms, sum of pauses ms, longest pause ms, duration ms}
    final List<String> gcNames = new ArrayList<>();
    final List<String> gcCauses = new ArrayList<>();
    volatile double cpuJvm;
    volatile double cpuMachine;
    private double gcPauseThisSecond;

    // ticks and per-second series (server thread)
    int[] tickMicros = new int[1200];
    int ticks;
    final List<double[]> seconds = new ArrayList<>();
    private long secondStart;
    private int secondTicks;
    private long secondTickNanos;
    private long secondMaxNanos;
    final List<long[]> spikes = new ArrayList<>(); // {tick index, offset ms, duration micros}

    volatile String stopReason;
    /** Exact server timings (null when profiler.instrument is off). */
    @org.jspecify.annotations.Nullable ServerTimings timings;

    // lag spikes: the server thread's CPU samples taken during each slow tick (JFR thread)
    static final int MAX_SPIKE_TRACES = 300;
    private static final int RING = 4096;
    private final java.util.concurrent.ConcurrentLinkedQueue<long[]> newSpikes = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final long[] ringTime = new long[RING];
    private final int[][] ringStack = new int[RING][];
    private int ringNext;
    final List<SpikeTrace> spikeTraces = new ArrayList<>();

    /** One slow tick: its window in epoch nanoseconds and the samples that fell inside it. */
    static final class SpikeTrace {
        final long tick, offsetMs, micros, from, to;
        final CallTree tree;

        SpikeTrace(final long[] spike, final CallTree tree) {
            this.tick = spike[0];
            this.offsetMs = spike[1];
            this.micros = spike[2];
            this.from = spike[3];
            this.to = spike[4];
            this.tree = tree;
        }
    }

    ProfilerSession(final String startedBy, final int intervalMillis, final long maxSeconds) {
        this.startedBy = startedBy;
        this.intervalMillis = intervalMillis;
        this.maxNanos = maxSeconds * 1_000_000_000L;
        this.frameIds.defaultReturnValue(-1);
        this.secondStart = this.startNanos;
        this.stream = new RecordingStream();
        this.stream.setReuse(true);
        this.stream.setOrdered(false);
        this.stream.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(intervalMillis));
        this.stream.enable("jdk.ObjectAllocationSample").with("throttle", "500/s");
        this.stream.enable("jdk.GarbageCollection");
        this.stream.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
        this.stream.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(5));
        this.stream.onEvent("jdk.ExecutionSample", this::onSample);
        this.stream.onEvent("jdk.ObjectAllocationSample", this::onAllocation);
        this.stream.onEvent("jdk.GarbageCollection", this::onGc);
        this.stream.onEvent("jdk.CPULoad", e -> {
            this.cpuJvm = e.getFloat("jvmUser") + e.getFloat("jvmSystem");
            this.cpuMachine = e.getFloat("machineTotal");
        });
        this.stream.onEvent("jdk.JavaMonitorEnter", this::onLock);
        this.stream.startAsync();
    }

    static String group(final String threadName) {
        if (threadName == null) return "unknown";
        if (threadName.equals(SERVER_THREAD)) return SERVER_THREAD;
        return DIGITS.matcher(threadName).replaceAll("#");
    }

    // ------------------------------------------------------------------ JFR thread

    private synchronized void onSample(final RecordedEvent event) {
        final RecordedThread thread = event.getThread("sampledThread");
        final RecordedStackTrace trace = event.getStackTrace();
        if (thread == null || trace == null) return;
        final String group = group(thread.getJavaName());
        final boolean serverThread = group.equals(SERVER_THREAD);
        final CallTree tree = this.trees.computeIfAbsent(group, g -> new CallTree(this.frames, this.frameIds));
        final List<RecordedFrame> list = trace.getFrames();
        int n = 0;
        for (int i = list.size() - 1; i >= 0 && n < this.stackBuffer.length; i--) { // JFR gives leaf first
            final RecordedFrame frame = list.get(i);
            if (!frame.isJavaFrame()) continue;
            this.stackBuffer[n++] = tree.frameId(frame.getMethod().getType().getName() + "." + frame.getMethod().getName());
        }
        tree.add(this.stackBuffer, n);
        if (serverThread) this.traceSpikes(event.getStartTime(), n);
    }

    private void traceSpikes(final java.time.Instant time, final int length) {
        final long at = time.getEpochSecond() * 1_000_000_000L + time.getNano();
        final int[] stack = java.util.Arrays.copyOf(this.stackBuffer, length);
        // spikes reported since the last sample: open them and give them the samples already seen
        for (long[] spike; (spike = this.newSpikes.poll()) != null; ) {
            if (this.spikeTraces.size() >= MAX_SPIKE_TRACES) {
                SpikeTrace shortest = this.spikeTraces.get(0);
                for (final SpikeTrace t : this.spikeTraces) if (t.micros < shortest.micros) shortest = t;
                if (shortest.micros >= spike[2]) continue;
                this.spikeTraces.remove(shortest);
            }
            final SpikeTrace trace = new SpikeTrace(spike, new CallTree(this.frames, this.frameIds, 64));
            for (int i = 0; i < RING; i++) {
                final int[] old = this.ringStack[i];
                if (old != null && this.ringTime[i] >= trace.from && this.ringTime[i] <= trace.to) trace.tree.add(old, old.length);
            }
            this.spikeTraces.add(trace);
        }
        for (final SpikeTrace trace : this.spikeTraces) {
            if (at >= trace.from && at <= trace.to) trace.tree.add(stack, length);
        }
        this.ringTime[this.ringNext] = at;
        this.ringStack[this.ringNext] = stack;
        this.ringNext = (this.ringNext + 1) % RING;
    }

    private synchronized void onAllocation(final RecordedEvent event) {
        final long weight = event.getLong("weight");
        final jdk.jfr.consumer.RecordedClass type = event.getClass("objectClass");
        this.allocatedByClass.addTo(type == null ? "?" : type.getName(), weight);
        final RecordedThread thread = event.getThread("eventThread");
        this.allocatedByThread.addTo(group(thread == null ? null : thread.getJavaName()), weight);
    }

    private synchronized void onGc(final RecordedEvent event) {
        final double offset = (event.getStartTime().toEpochMilli() - this.startMillis);
        final double pauses = event.getDuration("sumOfPauses").toNanos() / 1e6;
        this.gcs.add(new double[] {offset, pauses, event.getDuration("longestPause").toNanos() / 1e6, event.getDuration().toNanos() / 1e6});
        this.gcNames.add(event.getString("name"));
        this.gcCauses.add(event.getString("cause"));
        this.gcPauseThisSecond += pauses;
    }

    private synchronized void onLock(final RecordedEvent event) {
        final jdk.jfr.consumer.RecordedClass type = event.getClass("monitorClass");
        final long nanos = event.getDuration().toNanos();
        final long[] stat = this.locks.computeIfAbsent(type == null ? "?" : type.getName(), k -> new long[3]);
        stat[0]++;
        stat[1] += nanos;
        stat[2] = Math.max(stat[2], nanos);
    }

    // ------------------------------------------------------------------ server thread

    /** Returns true when the session reached its maximum length. */
    boolean tick(final long tickStart, final long tickEnd) {
        final long nanos = tickEnd - tickStart;
        if (this.ticks == this.tickMicros.length) this.tickMicros = java.util.Arrays.copyOf(this.tickMicros, this.ticks * 2);
        this.tickMicros[this.ticks] = (int) Math.min(Integer.MAX_VALUE, nanos / 1000);
        if (nanos > 50_000_000L) {
            final long[] spike = {this.ticks, (tickEnd - this.startNanos) / 1_000_000L, nanos / 1000,
                this.epochNanos(tickStart) - 2_000_000L, this.epochNanos(tickEnd) + 2_000_000L};
            if (this.spikes.size() < 5000) this.spikes.add(spike);
            this.newSpikes.add(spike);
        }
        this.ticks++;
        this.secondTicks++;
        this.secondTickNanos += nanos;
        this.secondMaxNanos = Math.max(this.secondMaxNanos, nanos);
        if (tickEnd - this.secondStart >= 1_000_000_000L) {
            this.snapshot(tickEnd);
        }
        return tickEnd - this.startNanos >= this.maxNanos;
    }

    private long epochNanos(final long nanoTime) {
        return this.startMillis * 1_000_000L + (nanoTime - this.startNanos);
    }

    private void snapshot(final long now) {
        final double elapsed = (now - this.secondStart) / 1e9;
        final MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        int entities = 0;
        int chunks = 0;
        for (final World world : Bukkit.getWorlds()) {
            entities += world.getEntityCount();
            chunks += world.getChunkCount();
        }
        final double gcPause;
        synchronized (this) {
            gcPause = this.gcPauseThisSecond;
            this.gcPauseThisSecond = 0;
        }
        this.seconds.add(new double[] {
            (now - this.startNanos) / 1e9,                           // 0 offset s
            this.secondTicks / elapsed,                               // 1 TPS
            this.secondTicks == 0 ? 0 : this.secondTickNanos / 1e6 / this.secondTicks, // 2 MSPT avg
            this.secondMaxNanos / 1e6,                                // 3 MSPT max
            heap.getUsed(),                                           // 4 heap used
            heap.getCommitted(),                                      // 5 heap committed
            cpu(true),                                                // 6 CPU process (0..1)
            cpu(false),                                               // 7 CPU machine (0..1)
            Bukkit.getOnlinePlayers().size(),                         // 8 players
            entities,                                                 // 9 entities
            chunks,                                                   // 10 loaded chunks
            gcPause                                                   // 11 GC pause ms
        });
        this.secondStart = now;
        this.secondTicks = 0;
        this.secondTickNanos = 0;
        this.secondMaxNanos = 0;
    }

    private long lastCpuTime = -1;
    private long lastCpuWall;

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

    void close() {
        this.stream.stop(); // flushes the events still buffered
        this.stream.close();
    }

    long elapsedNanos() {
        return System.nanoTime() - this.startNanos;
    }

    synchronized long samples() {
        long sum = 0;
        for (final CallTree tree : this.trees.values()) sum += tree.samples;
        return sum;
    }
}
