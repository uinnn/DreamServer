package com.dreamserver.profiler;

import com.dreamserver.template.GlobalSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dream Profiler entry point. Costs nothing when no session runs: the tick hook is one volatile read.
 * Reports go to {@code profiler/<id>.json.gz} and are served by {@link ProfilerWeb}.
 */
public final class DreamProfiler {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    public static final Path FOLDER = Path.of("profiler");

    private static volatile @Nullable ProfilerSession session;
    private static @Nullable Consumer<String> onAutoStop;
    private static volatile @Nullable Thread writer;
    /** Non-null while a session records exact server timings; every hook below is one read of this field when idle. */
    private static volatile @Nullable ServerTimings timings;
    private static volatile @Nullable BlackBox blackBox;
    /** Server stopping, or the black box failed: do not create another one. */
    private static volatile boolean blackBoxBlocked;
    /** Per-second data for the live page and the history; only runs while one of them is on. */
    private static volatile @Nullable LiveStats live;
    private static volatile @Nullable History history;
    private static @Nullable SecondSeries series;
    private static boolean statsBlocked;
    private static boolean plansBlocked;

    /** Marks of the plugin modules; null when no exact recording runs. */
    static @Nullable ModuleStats modules() {
        final ServerTimings t = timings;
        return t == null ? null : t.modules;
    }

    static @Nullable LiveStats live() {
        return live;
    }

    static void lagReported(final String id, final BlackBox.Trigger cause) {
        final net.minecraft.server.MinecraftServer server = net.minecraft.server.MinecraftServer.getServer();
        server.execute(() -> { // the history may be closing: only the server thread touches it
            final History current = history;
            if (current != null) current.lag(id, cause);
        });
    }

    private static void stats(final long tickStart, final long tickEnd) {
        History current = history;
        final boolean wanted = GlobalSettings.INSTANCE.profilerHistoryEnabled;
        if (wanted != (current != null)) { // first tick, or dream.yml changed
            if (current != null) current.close(false);
            history = current = wanted ? new History() : null;
        }
        if (current == null && !ProfilerWeb.enabled()) {
            series = null;
            live = null;
            return;
        }
        if (series == null) {
            series = new SecondSeries(tickStart);
            live = new LiveStats();
        }
        live.ticked(tickEnd);
        if (current != null) current.tick(tickEnd - tickStart);
        final double[] row = series.tick(tickStart, tickEnd);
        if (row == null) return;
        live.add(row);
        if (current != null) current.second(row);
    }

    /** The black box measures exactly for the rest of its window (server thread). */
    static void attach(final ServerTimings exact) {
        if (timings == null) timings = exact;
    }

    static void detach(final ServerTimings exact) {
        if (timings == exact) timings = null;
    }

    // ------------------------------------------------------------------ hooks called by the game code

    /** Start of a measured section: 0 when nothing is recorded (or this server tick is not one of the sampled ones). */
    public static long start() {
        final ServerTimings t = timings;
        if (t == null || (!t.sampleThisTick && Thread.currentThread() == t.mainThread)) return 0L;
        return System.nanoTime();
    }

    /** {@link #start()} for an entity: also remembers whose AI runs next. */
    public static long entityStart(final net.minecraft.world.entity.Entity entity) {
        final ServerTimings t = timings;
        if (t == null || !t.sampleThisTick) return 0L;
        t.beginEntity(entity);
        return System.nanoTime();
    }

    /** Start of an AI task of the mob being ticked; 0 when AI is not measured. */
    public static long aiStart() {
        final ServerTimings t = timings;
        return t == null || t.currentAi == null ? 0L : System.nanoTime();
    }

    /** {@code check}: the task was only deciding whether to run. */
    public static void aiEnd(final String kind, final Class<?> type, final boolean check, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t == null) return;
        final var tasks = t.currentAi;
        if (tasks != null) try { t.ai(tasks, kind, type, check, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** A generation step of a chunk finished (any thread); the time includes waiting for a free worker. */
    public static void chunkStepEnd(final net.minecraft.server.level.ServerLevel level, final net.minecraft.world.level.ChunkPos pos, final String step, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.chunkStep(level, pos, step, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** Network threads: a packet was encoded or decoded. */
    public static void packet(final io.netty.channel.Channel channel, final net.minecraft.network.protocol.PacketType<?> type, final int size, final boolean sent) {
        final ServerTimings t = timings;
        if (t != null) try { t.network.packet(channel, type, size, sent); } catch (final RuntimeException ex) { fail(ex); }
    }

    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();

    /** CPU time of the current thread; 0 when the JVM cannot tell. */
    public static long threadCpu() {
        return THREADS.isCurrentThreadCpuTimeSupported() ? Math.max(0, THREADS.getCurrentThreadCpuTime()) : 0L;
    }

    public static void asyncTaskEnd(final org.bukkit.plugin.Plugin owner, final @Nullable Class<?> taskClass, final long start, final long cpuStart) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.asyncTask(owner, taskClass == null ? "?" : taskClass, System.nanoTime() - start, Math.max(0, threadCpu() - cpuStart)); } catch (final RuntimeException ex) { fail(ex); }
    }

    public static void entityEnd(final net.minecraft.world.entity.Entity entity, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.currentAi = null; t.entity(entity, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    public static void blockEntityEnd(final net.minecraft.world.level.block.entity.BlockEntity blockEntity, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.blockEntity(blockEntity, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    public static void listenerEnd(final org.bukkit.plugin.RegisteredListener listener, final org.bukkit.event.Event event, final long start, final boolean wasCancelled) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.listener(listener, event, start, System.nanoTime() - start, wasCancelled); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** An event went through all its listeners. */
    public static void eventEnd(final org.bukkit.event.Event event, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.events.event(event, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** Commands are few: all of them are timed, not only those of the measured ticks. */
    public static long commandStart() {
        return timings == null ? 0L : System.nanoTime();
    }

    public static void commandEnd(final net.minecraft.commands.CommandSourceStack source, final String command, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.commands.add(source, command, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    public static boolean eventCancelled(final org.bukkit.event.Event event) {
        try { return EventStats.cancelled(event); } catch (final RuntimeException ex) { return false; } // an event of a plugin may fail
    }

    public static void taskEnd(final org.bukkit.plugin.Plugin owner, final @Nullable Class<?> taskClass, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.task(owner, taskClass == null ? "?" : taskClass, start, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** Chunk IO from any thread: kind is read, write, parse or serialize. */
    public static void chunkIoEnd(final String kind, final long start) {
        if (start == 0L) return;
        final ServerTimings t = timings;
        if (t != null) try { t.chunkIo(kind, System.nanoTime() - start); } catch (final RuntimeException ex) { fail(ex); }
    }

    /** A bug in the profiler must never reach the game: stop the exact timings and log it. */
    private static void fail(final RuntimeException ex) {
        if (timings != null) {
            timings = null;
            LOGGER.error("Exact server timings disabled for this session after an error", ex);
        }
    }

    /** MinecraftServer.createProfiler: adds the stage profiler to the tick's profiler while recording. */
    public static net.minecraft.util.profiling.ProfilerFiller tickProfiler(final net.minecraft.util.profiling.ProfilerFiller filler) {
        final ServerTimings t = timings;
        if (t == null || !t.attachStages()) return filler;
        return net.minecraft.util.profiling.ProfilerFiller.combine(filler, t.stages);
    }

    private DreamProfiler() {
    }

    public static boolean running() {
        return session != null;
    }

    /** Called by MinecraftServer at the end of every tick. */
    public static void tickEnd(final long tickStart, final long tickEnd) {
        final ServerTimings t = timings;
        if (t != null) t.endTick();
        final ProfilerSession current = session;
        if (current != null && current.tick(tickStart, tickEnd)) {
            current.stopReason = "time limit";
            final String id = stop();
            final Consumer<String> listener = onAutoStop;
            if (listener != null && id != null) listener.accept(id);
        }
        if (!statsBlocked) {
            try {
                stats(tickStart, tickEnd);
            } catch (final RuntimeException ex) { // never reaches the game
                statsBlocked = true;
                LOGGER.error("Live data and history turned off after an error", ex);
            }
        }
        if (!plansBlocked) {
            try {
                Plans.tick(tickStart, tickEnd);
            } catch (final RuntimeException ex) { // never reaches the game
                plansBlocked = true;
                LOGGER.error("Time profiles and setting tests turned off after an error", ex);
            }
        }
        if (!backgroundBlocked) {
            try {
                background(tickStart, tickEnd);
            } catch (final RuntimeException ex) { // never reaches the game
                backgroundBlocked = true;
                LOGGER.error("Recording in the background turned off after an error", ex);
            }
        }
        final boolean wanted = GlobalSettings.INSTANCE.profilerBoxEnabled && !blackBoxBlocked;
        BlackBox box = blackBox;
        if (wanted != (box != null)) { // first tick, or dream.yml changed
            if (box != null) box.close(false);
            blackBox = box = wanted ? new BlackBox() : null;
        }
        if (box != null) {
            try {
                box.tick(tickStart, tickEnd, session != null || MemoryAnalyzer.status() != null);
            } catch (final RuntimeException ex) { // never reaches the game
                blackBoxBlocked = true;
                LOGGER.error("Lag black box turned off after an error", ex);
            }
        }
    }

    // ------------------------------------------------------------------ recording in the background

    static final String BACKGROUND_SUFFIX = "-bg";
    private static final long WORTH_KEEPING = 60_000_000_000L;
    /** Recording since the server started (profiler.background.*); gives way to a recording by hand and to a memory analysis. */
    private static @Nullable ProfilerSession background; // server thread
    private static boolean backgroundSeen; // somebody was online meanwhile
    private static boolean backgroundBlocked;

    private static void background(final long tickStart, final long tickEnd) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        final boolean wanted = s.profilerBackground && session == null && MemoryAnalyzer.status() == null && !stopping;
        if (background == null) {
            if (!wanted) return;
            final ProfilerSession created = new ProfilerSession(ProfilerSession.BACKGROUND, Math.max(1, s.profilerBackgroundIntervalMs), Math.max(1, s.profilerBackgroundMinutes) * 60L);
            if (s.profilerBackgroundExact) timings = created.timings = new ServerTimings(s.profilerStageDepth, s.profilerInstrumentEvery);
            background = created;
            backgroundSeen = false;
            return;
        }
        backgroundSeen |= net.minecraft.server.MinecraftServer.getServer().getPlayerCount() > 0;
        if (!wanted) endBackground("another recording started", null);
        else if (background.tick(tickStart, tickEnd)) endBackground("time limit", null);
    }

    /** Ends it and writes what is worth keeping; the next one begins by itself. Null when nothing is written. */
    private static @Nullable String endBackground(final String reason, final @Nullable Consumer<String> written) {
        final ProfilerSession ended = background;
        if (ended == null) return null;
        background = null;
        if (ended.timings != null && timings == ended.timings) timings = null;
        if (written == null && (!backgroundSeen || ended.elapsedNanos() < WORTH_KEEPING)) { // an empty server has nothing to show
            Thread.ofPlatform().name("DreamProfiler-close").daemon(true).start(ended::close);
            return null;
        }
        ended.stopReason = reason;
        return write(ended, BACKGROUND_SUFFIX, written);
    }

    /** Writes what was recorded in the background until now; {@code written} gets the id, on another thread. False when it is off or just began. */
    public static boolean saveBackground(final long leastSeconds, final Consumer<String> written) {
        final ProfilerSession current = background;
        return current != null && current.elapsedNanos() >= leastSeconds * 1_000_000_000L && endBackground("opened", written) != null;
    }

    /** Seconds of the recording in the background, or -1 when there is none. */
    public static long backgroundSeconds() {
        final ProfilerSession current = background;
        return current == null ? -1 : current.elapsedNanos() / 1_000_000_000L;
    }

    /** State of the black box for /dream profiler status; null when it is off. */
    public static @Nullable BlackBoxStatus blackBoxStatus() {
        final BlackBox box = blackBox;
        return box == null ? null : new BlackBoxStatus(box.pending(), box.written(), box.cooldownSeconds());
    }

    public record BlackBoxStatus(boolean recordingLag, int reports, long cooldownSeconds) {
    }

    /** Starts a session; false if one is already running. */
    public static synchronized boolean start(final String startedBy, final int minutes, final @Nullable Consumer<String> autoStopListener) {
        if (session != null || MemoryAnalyzer.status() != null) return false;
        final BlackBox box = blackBox;
        if (box != null) box.finish(); // its exact timings must not mix with this session's
        final int max = minutes > 0 ? minutes : Math.max(1, GlobalSettings.INSTANCE.profilerMaxMinutes);
        final ProfilerSession created = new ProfilerSession(startedBy, Math.max(1, GlobalSettings.INSTANCE.profilerIntervalMs), max * 60L);
        if (GlobalSettings.INSTANCE.profilerInstrument) {
            created.timings = new ServerTimings(GlobalSettings.INSTANCE.profilerStageDepth, GlobalSettings.INSTANCE.profilerInstrumentEvery);
            timings = created.timings;
        }
        session = created;
        onAutoStop = autoStopListener;
        LOGGER.info("Profiler started by {} (up to {} min)", startedBy, max);
        return true;
    }

    /** Stops the session and writes the report; returns the id of the report being written, or null when nothing was running. */
    public static synchronized @Nullable String stop() {
        final ProfilerSession current = session;
        if (current == null) return null;
        session = null;
        timings = null;
        if (current.stopReason == null) current.stopReason = "stopped";
        return write(current, "", null);
    }

    private static String write(final ProfilerSession current, final String suffix, final @Nullable Consumer<String> written) {
        current.plugins = PluginFacts.collect();
        final String id = LocalDateTime.now().format(ID) + suffix;
        // JFR flush + writing take ~0.1-1 s: never on the server thread
        writer = Thread.ofPlatform().name("DreamProfiler-writer").daemon(false).start(() -> {
            final long t0 = System.nanoTime();
            try {
                current.close();
                if (current.timings != null && !stopping) current.terrain = TerrainRenderer.render(current.timings);
                final Path file = ReportWriter.write(current, FOLDER, id);
                LOGGER.info("Profiler report {} written ({} KB, {} ms)", file, Files.size(file) / 1024, (System.nanoTime() - t0) / 1_000_000L);
                prune();
                if (written != null) written.accept(id);
            } catch (final Exception ex) {
                LOGGER.error("Could not write the profiler report", ex);
            }
        });
        return id;
    }

    /** The server thread waits for the writers while it stops, so they must not ask it for anything. */
    static volatile boolean stopping;

    /** Server stopping: write the running session and wait for it, then close the viewer. */
    public static void shutdown() {
        stopping = true;
        final ProfilerSession current = session;
        final boolean saved = current == null && endBackground("server stopping", null) != null;
        if (current != null || saved) {
            if (current != null) {
                current.stopReason = "server stopping";
                stop();
            }
            final Thread writer = DreamProfiler.writer;
            if (writer != null) {
                try {
                    writer.join(30_000L);
                } catch (final InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        blackBoxBlocked = true;
        final BlackBox box = blackBox;
        blackBox = null;
        if (box != null) box.close(true);
        statsBlocked = true;
        final History past = history;
        history = null;
        if (past != null) past.close(true);
        ProfilerWeb.stop();
    }

    public static @Nullable Status status() {
        final ProfilerSession current = session;
        if (current == null) return null;
        return new Status(current.startedBy, current.elapsedNanos() / 1_000_000_000L, current.maxNanos / 1_000_000_000L, current.ticks, current.samples());
    }

    public record Status(String startedBy, long elapsedSeconds, long maxSeconds, int ticks, long samples) {
    }

    /** Report ids, newest first. */
    public static List<String> reports() {
        if (!Files.isDirectory(FOLDER)) return List.of();
        try (Stream<Path> files = Files.list(FOLDER)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json.gz"))
                .map(n -> n.substring(0, n.length() - ".json.gz".length())).sorted(Comparator.reverseOrder()).toList();
        } catch (final IOException ex) {
            return List.of();
        }
    }

    /** Automatic reports have their own limit, so they never push out the ones recorded by hand. */
    static synchronized void prune() throws IOException {
        int manual = 0;
        int automatic = 0;
        int memory = 0;
        int own = 0;
        for (final String id : reports()) {
            final boolean auto = id.endsWith(BlackBox.SUFFIX);
            if (id.endsWith(BACKGROUND_SUFFIX)) {
                if (++own > Math.max(1, GlobalSettings.INSTANCE.profilerBackgroundKeep)) Files.deleteIfExists(FOLDER.resolve(id + ".json.gz"));
                continue;
            }
            final int kept = auto ? ++automatic : id.endsWith(MemoryAnalyzer.SUFFIX) ? ++memory : ++manual;
            final int limit = auto ? GlobalSettings.INSTANCE.profilerBoxKeepReports : GlobalSettings.INSTANCE.profilerKeepReports;
            if (kept > Math.max(1, limit)) Files.deleteIfExists(FOLDER.resolve(id + ".json.gz"));
        }
    }
}
