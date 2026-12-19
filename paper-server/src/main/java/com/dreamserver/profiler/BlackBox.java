package com.dreamserver.profiler;

import com.dreamserver.template.GlobalSettings;
import com.dreamserver.ui.Card;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lag black box (profiler.black-box, off by default): a light recording that only remembers the last seconds. When a
 * tick is too slow, or TPS stays low, the seconds before and after it become a normal report ({@code <id>-auto}).
 * If the lag goes on after the trigger, exact timings are switched on for the rest of the window. A server that stops
 * ticking altogether is noticed by a separate thread, so the report exists even if the watchdog kills the server.
 */
final class BlackBox {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    static final String SUFFIX = "-auto";
    private static final String PERMISSION = "dreamserver.command.dream";
    /** Startup is slow by nature (worlds, JIT): nothing triggers in the first minute. */
    private static final long GRACE_NANOS = 60_000_000_000L;
    /** JFR hands events over about once per second. */
    private static final long JFR_DELAY_MILLIS = 2_500L;
    private static final int MAX_SAMPLES = 60_000;
    private static final int MAX_TICKS = 50_000;
    private static final int MAX_FRAMES = 200_000;

    private record Sample(long at, String group, int[] stack) {
    }

    private record Gc(long at, double pauses, double longest, double duration, String name, String cause) {
    }

    private record Lock(long at, String type, long nanos) {
    }

    /** What made the black box write a report. */
    record Trigger(String kind, double value, double limit, long tickStart, long tickEnd) {
    }

    private final int intervalMillis;
    private final long beforeNanos;
    private final long afterNanos;
    private final long created = System.nanoTime();

    // JFR thread, guarded by this
    private @Nullable RecordingStream stream;
    private boolean closed;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private final ArrayDeque<Gc> gcs = new ArrayDeque<>();
    private final ArrayDeque<Lock> locks = new ArrayDeque<>();
    private List<String> frames = new ArrayList<>();
    private final Object2IntOpenHashMap<String> frameIds = new Object2IntOpenHashMap<>();
    private int[] buffer = new int[128];

    // server thread; ticks, seconds and lastEnd are guarded by ticks because the freeze check copies them
    private long lastEnd = this.created;
    private final ArrayDeque<long[]> ticks = new ArrayDeque<>(); // {start, end} nanoTime
    private final ArrayDeque<double[]> seconds = new ArrayDeque<>();
    private final SecondSeries series = new SecondSeries(this.created);
    private int lowSeconds;
    private @Nullable Trigger trigger;
    private @Nullable ServerTimings timings;
    private boolean cooling;
    private long nextAllowed;
    private volatile @Nullable Thread writer;
    private final java.util.concurrent.atomic.AtomicInteger written = new java.util.concurrent.atomic.AtomicInteger();

    BlackBox() {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        this.intervalMillis = Math.max(10, s.profilerBoxIntervalMs);
        this.beforeNanos = Math.clamp(s.profilerBoxSecondsBefore, 5, 300) * 1_000_000_000L;
        this.afterNanos = Math.clamp(s.profilerBoxSecondsAfter, 1, 120) * 1_000_000_000L;
        this.frameIds.defaultReturnValue(-1);
        // starting JFR takes a moment: not on the server thread
        Thread.ofPlatform().name("DreamProfiler-blackbox").daemon(true).start(() -> {
            this.open();
            this.watchFreezes();
        });
    }

    /** The tick loop counts up even while paused without players, so a counter that stands still means a frozen tick. */
    private void watchFreezes() {
        int seen = net.minecraft.server.MinecraftServer.currentTick;
        long since = System.nanoTime();
        boolean reported = false;
        while (true) {
            try {
                Thread.sleep(1000L);
            } catch (final InterruptedException ex) {
                return;
            }
            synchronized (this) {
                if (this.closed) return;
            }
            final int now = net.minecraft.server.MinecraftServer.currentTick;
            final int limit = GlobalSettings.INSTANCE.profilerBoxFreezeSeconds;
            if (now != seen) {
                seen = now;
                since = System.nanoTime();
                reported = false;
            } else if (!reported && limit > 0 && System.nanoTime() - since >= limit * 1_000_000_000L) {
                reported = true;
                final long end = System.nanoTime();
                final List<long[]> tickCopy;
                final List<double[]> secondCopy;
                final long start;
                synchronized (this.ticks) {
                    start = this.lastEnd;
                    tickCopy = new ArrayList<>(this.ticks);
                    secondCopy = this.copySeconds();
                }
                tickCopy.add(new long[] {start, end}); // the tick that has not ended
                this.save(new Trigger("freeze", (end - start) / 1e6, limit * 1000.0, start, end), null, tickCopy, secondCopy, end);
            }
        }
    }

    private List<double[]> copySeconds() {
        final List<double[]> copy = new ArrayList<>();
        for (final double[] row : this.seconds) copy.add(row.clone());
        return copy;
    }

    private void open() {
        try {
            final RecordingStream opened = new RecordingStream();
            ProfilerSession.withoutGameEvents(opened);
            opened.setReuse(true);
            opened.setOrdered(false);
            opened.setMaxSize(32L << 20);
            opened.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(this.intervalMillis));
            opened.enable("jdk.GarbageCollection");
            opened.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
            opened.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(20)).withoutStackTrace();
            opened.onEvent("jdk.ExecutionSample", this::onSample);
            opened.onEvent("jdk.GarbageCollection", this::onGc);
            opened.onEvent("jdk.JavaMonitorEnter", this::onLock);
            opened.onEvent("jdk.CPULoad", e -> {
                this.series.cpuJvm = e.getFloat("jvmUser") + e.getFloat("jvmSystem");
                this.series.cpuMachine = e.getFloat("machineTotal");
            });
            opened.startAsync();
            synchronized (this) {
                if (!this.closed) {
                    this.stream = opened;
                    LOGGER.info("Lag black box on: remembers the last {} s", this.beforeNanos / 1_000_000_000L);
                    return;
                }
            }
            opened.close();
        } catch (final Throwable ex) { // JFR missing or disabled in this JVM
            LOGGER.error("Lag black box: CPU samples are not available", ex);
        }
    }

    // ------------------------------------------------------------------ JFR thread

    private static long nanos(final Instant time) {
        return time.getEpochSecond() * 1_000_000_000L + time.getNano();
    }

    /** Oldest moment still needed: the window, the time after it and the JFR delay, with some slack. */
    private long keepFrom(final long now) {
        return now - this.beforeNanos - this.afterNanos - 10_000_000_000L;
    }

    private synchronized void onSample(final RecordedEvent event) {
        final RecordedThread thread = event.getThread("sampledThread");
        final RecordedStackTrace trace = event.getStackTrace();
        if (thread == null || trace == null) return;
        if (this.frames.size() > MAX_FRAMES) { // hidden classes can add names forever: start over
            this.frames = new ArrayList<>();
            this.frameIds.clear();
            this.samples.clear();
        }
        final List<RecordedFrame> list = trace.getFrames();
        if (list.size() > this.buffer.length) this.buffer = new int[list.size()];
        int n = 0;
        for (int i = list.size() - 1; i >= 0; i--) { // JFR gives leaf first
            final RecordedFrame frame = list.get(i);
            if (!frame.isJavaFrame()) continue;
            final String name = ProfilerSession.frameName(frame);
            int id = this.frameIds.getInt(name);
            if (id == -1) {
                id = this.frames.size();
                this.frames.add(name);
                this.frameIds.put(name, id);
            }
            this.buffer[n++] = id;
        }
        final long at = nanos(event.getStartTime());
        this.samples.addLast(new Sample(at, ProfilerSession.group(thread.getJavaName()), Arrays.copyOf(this.buffer, n)));
        final long from = this.keepFrom(at);
        while (this.samples.size() > MAX_SAMPLES || this.samples.getFirst().at < from) this.samples.removeFirst();
    }

    private synchronized void onGc(final RecordedEvent event) {
        final long at = nanos(event.getStartTime());
        this.gcs.addLast(new Gc(at, event.getDuration("sumOfPauses").toNanos() / 1e6, event.getDuration("longestPause").toNanos() / 1e6,
            event.getDuration().toNanos() / 1e6, event.getString("name"), event.getString("cause")));
        while (this.gcs.getFirst().at < this.keepFrom(at)) this.gcs.removeFirst();
    }

    private synchronized void onLock(final RecordedEvent event) {
        final long at = nanos(event.getStartTime());
        final RecordedClass type = event.getClass("monitorClass");
        this.locks.addLast(new Lock(at, type == null ? "?" : type.getName(), event.getDuration().toNanos()));
        while (this.locks.size() > 10_000 || this.locks.getFirst().at < this.keepFrom(at)) this.locks.removeFirst();
    }

    // ------------------------------------------------------------------ server thread

    void tick(final long start, final long end, final boolean manualRunning) {
        final double[] row = this.series.tick(start, end);
        synchronized (this.ticks) {
            this.lastEnd = end;
            this.ticks.addLast(new long[] {start, end});
            final long from = this.keepFrom(end);
            while (this.ticks.size() > MAX_TICKS || this.ticks.getFirst()[1] < from) this.ticks.removeFirst();
            if (row != null) {
                this.seconds.addLast(row);
                while (this.seconds.getFirst()[0] < from) this.seconds.removeFirst();
            }
        }

        if (row != null && this.timings != null) this.timings.network.second();
        final GlobalSettings s = GlobalSettings.INSTANCE;
        final Trigger current = this.trigger;
        if (current != null) {
            if (this.timings == null && s.profilerBoxDeep && end - start > 50_000_000L) this.measure();
            if (end - current.tickEnd >= this.afterNanos) this.finish();
            return;
        }
        if (row != null) {
            // /tick rate can lower the target: do not call that lag
            final double limit = Math.min(s.profilerBoxLowTps, Bukkit.getServerTickManager().getTickRate() * 0.75);
            this.lowSeconds = row[SecondSeries.TPS] < limit ? this.lowSeconds + 1 : 0;
        }
        if (manualRunning || this.waitNanos(end) > 0) return;
        if (s.profilerBoxSpikeMs > 0 && end - start >= s.profilerBoxSpikeMs * 1_000_000L) {
            this.trigger = new Trigger("spike", (end - start) / 1e6, s.profilerBoxSpikeMs, start, end);
        } else if (s.profilerBoxLowTps > 0 && this.lowSeconds >= Math.max(1, s.profilerBoxLowTpsSeconds)) {
            this.trigger = new Trigger("low-tps", this.seconds.getLast()[SecondSeries.TPS], s.profilerBoxLowTps, start, end);
            if (s.profilerBoxDeep) this.measure();
        }
    }

    private void measure() {
        // every tick, not one in N: the window is short and a lagging server runs few ticks in it
        this.timings = new ServerTimings(GlobalSettings.INSTANCE.profilerStageDepth, 1);
        DreamProfiler.attach(this.timings);
    }

    /** Ends the window now (a manual session starts, or the time after the trigger is over). */
    void finish() {
        final Trigger current = this.trigger;
        if (current == null) return;
        final ServerTimings exact = this.timings;
        if (exact != null) DreamProfiler.detach(exact);
        this.trigger = null;
        this.timings = null;
        this.lowSeconds = 0;
        final long now = System.nanoTime();
        this.cooling = true;
        this.nextAllowed = now + Math.max(0, GlobalSettings.INSTANCE.profilerBoxCooldownMinutes) * 60_000_000_000L;
        this.save(current, exact, new ArrayList<>(this.ticks), this.copySeconds(), now);
    }

    private void save(final Trigger cause, final @Nullable ServerTimings exact, final List<long[]> tickCopy, final List<double[]> secondCopy, final long end) {
        // nanoTime and the wall clock drift apart over days: take the offset now, not at startup
        final long epochOffset = System.currentTimeMillis() * 1_000_000L - System.nanoTime();
        final String id = LocalDateTime.now().format(DreamProfiler.ID) + SUFFIX;
        this.written.incrementAndGet();
        this.writer = Thread.ofPlatform().name("DreamProfiler-writer").daemon(false)
            .start(() -> this.write(id, cause, exact, tickCopy, secondCopy, end, epochOffset));
    }

    boolean pending() {
        return this.trigger != null;
    }

    int written() {
        return this.written.get();
    }

    private long waitNanos(final long now) {
        final long grace = GRACE_NANOS - (now - this.created);
        return Math.max(0, this.cooling ? Math.max(grace, this.nextAllowed - now) : grace);
    }

    /** Seconds until another report may be written; 0 = ready. */
    long cooldownSeconds() {
        return this.waitNanos(System.nanoTime()) / 1_000_000_000L;
    }

    void close(final boolean wait) {
        this.finish();
        final Thread last = this.writer;
        if (wait && last != null) {
            try {
                last.join(30_000L);
            } catch (final InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        final RecordingStream open;
        synchronized (this) {
            this.closed = true;
            open = this.stream;
            this.stream = null;
        }
        if (open != null) Thread.ofPlatform().name("DreamProfiler-blackbox").daemon(true).start(open::close);
    }

    // ------------------------------------------------------------------ writer thread

    private void write(final String id, final Trigger cause, final @Nullable ServerTimings exact, final List<long[]> tickCopy,
                       final List<double[]> secondCopy, final long end, final long epochOffset) {
        try {
            Thread.sleep(JFR_DELAY_MILLIS);
            long start = cause.tickStart - this.beforeNanos;
            for (final long[] tick : tickCopy) {
                if (tick[0] >= start) {
                    start = tick[0]; // the recording may be younger than the window
                    break;
                }
            }
            final long fromEpoch = start + epochOffset;
            final long toEpoch = end + epochOffset;
            final ProfilerSession s = new ProfilerSession("black box", this.intervalMillis, fromEpoch / 1_000_000L, start, end);
            s.stopReason = cause.kind;
            s.timings = exact;
            s.trigger = cause;
            for (final long[] tick : tickCopy) if (tick[0] >= start) s.recordTick(tick[0], tick[1]);
            synchronized (this) {
                for (final Sample sample : this.samples) {
                    if (sample.at >= fromEpoch && sample.at <= toEpoch) s.replay(sample.group, sample.stack, this.frames, sample.at);
                }
                for (final Gc gc : this.gcs) {
                    if (gc.at < fromEpoch || gc.at > toEpoch) continue;
                    s.addGc((gc.at - fromEpoch) / 1e6, gc.pauses, gc.longest, gc.duration, gc.name, gc.cause);
                    for (final double[] row : secondCopy) {
                        if (row[0] >= gc.at - epochOffset) {
                            row[SecondSeries.GC_PAUSE] += gc.pauses;
                            break;
                        }
                    }
                }
                for (final Lock lock : this.locks) {
                    if (lock.at >= fromEpoch && lock.at <= toEpoch) s.addLock(lock.type, lock.nanos);
                }
            }
            for (final double[] row : secondCopy) {
                if (row[0] < start) continue;
                row[0] = (row[0] - start) / 1e9;
                s.seconds.add(row);
            }
            if (exact != null && !DreamProfiler.stopping) s.terrain = TerrainRenderer.render(exact);
            final Path file = ReportWriter.write(s, DreamProfiler.FOLDER, id);
            LOGGER.info("Lag black box: {}; report {} written ({} KB)", describe(cause), file, Files.size(file) / 1024);
            DreamProfiler.prune();
            DreamProfiler.lagReported(id, cause);
            if (GlobalSettings.INSTANCE.profilerBoxNotify) announce(id, cause);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (final Exception ex) {
            LOGGER.error("Lag black box: could not write the report", ex);
        }
    }

    private static String describe(final Trigger cause) {
        return switch (cause.kind) {
            case "spike" -> String.format(Locale.ROOT, "a tick took %.0f ms", cause.value);
            case "freeze" -> String.format(Locale.ROOT, "the server was frozen for %.0f s", cause.value / 1000);
            default -> String.format(Locale.ROOT, "TPS stayed at %.1f", cause.value);
        };
    }

    private static void announce(final String id, final Trigger cause) {
        final net.minecraft.server.MinecraftServer server = net.minecraft.server.MinecraftServer.getServer();
        if (server == null || server.hasStopped()) return;
        server.execute(() -> {
            for (final Player player : Bukkit.getOnlinePlayers()) {
                if (!player.hasPermission(PERMISSION)) continue;
                final Card card = Card.of("#C8F031", "item/spyglass", "Dream Profiler", "lag recorded")
                    .section("Black box")
                    .stat("Cause", describe(cause), Card.WARN)
                    .stat("Report", id, Card.WHITE);
                if (ProfilerWeb.enabled()) card.link("Click to see what happened!", ProfilerWeb.link(id), "Opens " + ProfilerWeb.url());
                card.send(player);
            }
        });
    }
}
