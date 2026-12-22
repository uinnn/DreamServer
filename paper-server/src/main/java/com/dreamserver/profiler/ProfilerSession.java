package com.dreamserver.profiler;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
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
import org.jspecify.annotations.Nullable;

/**
 * One profiling run. JFR delivers CPU samples, allocations, GC and lock events on its own thread; the server thread
 * reports every tick and, once per second, a snapshot of the server. Everything is aggregated as it arrives, so the
 * memory used does not grow with the number of samples (only the tick and per-second series grow, a few bytes each).
 */
final class ProfilerSession {

    private static final Pattern DIGITS = Pattern.compile("\\d+");
    static final String SERVER_THREAD = "Server thread";

    final long startMillis;
    final long startNanos;
    private final long endNanos; // 0 while recording
    /** Started by the server itself, always on. */
    static final String BACKGROUND = "server";
    final String startedBy;
    final long maxNanos;
    final int intervalMillis;
    private final @Nullable RecordingStream stream; // null: built from the black box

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
    private double gcPauseThisSecond;

    // ticks and per-second series (server thread)
    int[] tickMicros = new int[1200];
    int ticks;
    final List<double[]> seconds = new ArrayList<>();
    private final SecondSeries series;
    final List<long[]> spikes = new ArrayList<>(); // {tick index, offset ms, duration micros}

    volatile String stopReason;
    /** Exact server timings (null when profiler.instrument is off). */
    @Nullable ServerTimings timings;
    @Nullable PluginFacts plugins;
    final ProfilerModules.Gauges gauges = new ProfilerModules.Gauges();
    /** Waits of the server thread; null when built from the black box. */
    private @Nullable BlockingStats blocking;

    @Nullable BlockingStats blocking() {
        return this.blocking;
    }
    @Nullable TerrainRenderer terrain;
    /** Why the black box wrote this report (null for sessions started by hand). */
    BlackBox.@Nullable Trigger trigger;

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
        this.startMillis = System.currentTimeMillis();
        this.startNanos = System.nanoTime();
        this.endNanos = 0;
        this.startedBy = startedBy;
        this.intervalMillis = intervalMillis;
        this.maxNanos = maxSeconds * 1_000_000_000L;
        this.frameIds.defaultReturnValue(-1);
        this.series = new SecondSeries(this.startNanos);
        this.stream = new RecordingStream();
        withoutGameEvents(this.stream);
        this.stream.setReuse(true);
        this.stream.setOrdered(false);
        this.stream.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(intervalMillis));
        // only class and thread are used: walking the stack of every allocation sample would be the expensive part
        this.stream.enable("jdk.ObjectAllocationSample").with("throttle", "500/s").withoutStackTrace();
        this.stream.enable("jdk.GarbageCollection");
        // Windows machines with broken performance counters print a warning every second for this; the CPU of the process is known without it
        if (!startedBy.equals(BACKGROUND) || !System.getProperty("os.name", "").startsWith("Windows")) this.stream.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
        this.stream.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(5)).withoutStackTrace();
        this.stream.onEvent("jdk.ExecutionSample", this::onSample);
        this.stream.onEvent("jdk.ObjectAllocationSample", this::onAllocation);
        this.stream.onEvent("jdk.GarbageCollection", this::onGc);
        this.stream.onEvent("jdk.CPULoad", e -> {
            this.series.cpuJvm = e.getFloat("jvmUser") + e.getFloat("jvmSystem");
            this.series.cpuMachine = e.getFloat("machineTotal");
        });
        this.stream.onEvent("jdk.JavaMonitorEnter", this::onLock);
        this.blocking = new BlockingStats(this.stream, this.startMillis);
        this.stream.startAsync();
    }

    /** A finished session: the black box replays its window into it and writes the report. */
    ProfilerSession(final String startedBy, final int intervalMillis, final long startMillis, final long startNanos, final long endNanos) {
        this.startMillis = startMillis;
        this.startNanos = startNanos;
        this.endNanos = endNanos;
        this.startedBy = startedBy;
        this.intervalMillis = intervalMillis;
        this.maxNanos = endNanos - startNanos;
        this.frameIds.defaultReturnValue(-1);
        this.series = new SecondSeries(startNanos);
        this.stream = null;
    }

    /** The game's own events are on for every recording and cost a string and a map lookup for each packet; nothing here reads them. */
    static void withoutGameEvents(final RecordingStream stream) {
        for (final String event : new String[] {"NetworkSummary", "PacketSent", "PacketReceived", "ServerTickTime", "ChunkGeneration", "ChunkRegionRead", "ChunkRegionWrite", "StructureGeneration", "LoadWorld", "ClientFps"}) {
            stream.disable("minecraft." + event);
        }
    }

    static String frameName(final RecordedFrame frame) {
        return frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
    }

    /** Adds a sample kept by the black box; {@code names} resolves its frame ids. Replay the ticks first. */
    synchronized void replay(final String group, final int[] stack, final List<String> names, final long at) {
        final CallTree tree = this.trees.computeIfAbsent(group, g -> new CallTree(this.frames, this.frameIds));
        final int n = Math.min(stack.length, this.stackBuffer.length);
        for (int i = 0; i < n; i++) this.stackBuffer[i] = tree.frameId(names.get(stack[i]));
        tree.add(this.stackBuffer, n, this.tenths(at));
        if (group.equals(SERVER_THREAD)) this.traceSpikes(at, n);
    }

    static String group(final @Nullable String threadName) {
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
            this.stackBuffer[n++] = tree.frameId(frameName(frame));
        }
        final java.time.Instant time = event.getStartTime();
        final long at = time.getEpochSecond() * 1_000_000_000L + time.getNano();
        tree.add(this.stackBuffer, n, this.tenths(at));
        if (serverThread) this.traceSpikes(at, n);
    }

    private long tenths(final long epochNanos) {
        return (epochNanos - this.startMillis * 1_000_000L) / 100_000_000L;
    }

    private void traceSpikes(final long at, final int length) {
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
        this.addGc(offset, pauses, event.getDuration("longestPause").toNanos() / 1e6, event.getDuration().toNanos() / 1e6, event.getString("name"), event.getString("cause"));
        this.gcPauseThisSecond += pauses;
    }

    synchronized void addGc(final double offset, final double pauses, final double longest, final double duration, final String name, final String cause) {
        this.gcs.add(new double[] {offset, pauses, longest, duration});
        this.gcNames.add(name);
        this.gcCauses.add(cause);
    }

    private synchronized void onLock(final RecordedEvent event) {
        final jdk.jfr.consumer.RecordedClass type = event.getClass("monitorClass");
        this.addLock(type == null ? "?" : type.getName(), event.getDuration().toNanos());
    }

    synchronized void addLock(final String type, final long nanos) {
        final long[] stat = this.locks.computeIfAbsent(type, k -> new long[3]);
        stat[0]++;
        stat[1] += nanos;
        stat[2] = Math.max(stat[2], nanos);
    }

    // ------------------------------------------------------------------ server thread

    /** Returns true when the session reached its maximum length. */
    boolean tick(final long tickStart, final long tickEnd) {
        this.recordTick(tickStart, tickEnd);
        final double[] row = this.series.tick(tickStart, tickEnd);
        if (row != null) {
            row[0] = (row[0] - this.startNanos) / 1e9;
            synchronized (this) {
                row[SecondSeries.GC_PAUSE] = this.gcPauseThisSecond;
                this.gcPauseThisSecond = 0;
            }
            this.seconds.add(row);
            this.gauges.sample();
            if (this.timings != null) this.timings.second();
        }
        return tickEnd - this.startNanos >= this.maxNanos;
    }

    void recordTick(final long tickStart, final long tickEnd) {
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
    }

    private long epochNanos(final long nanoTime) {
        return this.startMillis * 1_000_000L + (nanoTime - this.startNanos);
    }

    void close() {
        if (this.stream == null) return;
        this.stream.stop(); // flushes the events still buffered
        this.stream.close();
    }

    long elapsedNanos() {
        return (this.endNanos != 0 ? this.endNanos : System.nanoTime()) - this.startNanos;
    }

    synchronized long samples() {
        long sum = 0;
        for (final CallTree tree : this.trees.values()) sum += tree.samples;
        return sum;
    }
}
