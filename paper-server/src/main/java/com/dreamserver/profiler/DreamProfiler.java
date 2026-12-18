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
    private static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    public static final Path FOLDER = Path.of("profiler");

    private static volatile @Nullable ProfilerSession session;
    private static @Nullable Consumer<String> onAutoStop;
    private static volatile @Nullable Thread writer;

    private DreamProfiler() {
    }

    public static boolean running() {
        return session != null;
    }

    /** Called by MinecraftServer at the end of every tick. */
    public static void tickEnd(final long tickStart, final long tickEnd) {
        final ProfilerSession current = session;
        if (current != null && current.tick(tickStart, tickEnd)) {
            current.stopReason = "time limit";
            final String id = stop();
            final Consumer<String> listener = onAutoStop;
            if (listener != null && id != null) listener.accept(id);
        }
    }

    /** Starts a session; false if one is already running. */
    public static synchronized boolean start(final String startedBy, final int minutes, final @Nullable Consumer<String> autoStopListener) {
        if (session != null) return false;
        final int max = minutes > 0 ? minutes : Math.max(1, GlobalSettings.INSTANCE.profilerMaxMinutes);
        session = new ProfilerSession(startedBy, Math.max(1, GlobalSettings.INSTANCE.profilerIntervalMs), max * 60L);
        onAutoStop = autoStopListener;
        LOGGER.info("Profiler started by {} (up to {} min)", startedBy, max);
        return true;
    }

    /** Stops the session and writes the report; returns the id of the report being written, or null when nothing was running. */
    public static synchronized @Nullable String stop() {
        final ProfilerSession current = session;
        if (current == null) return null;
        session = null;
        if (current.stopReason == null) current.stopReason = "stopped";
        final String id = LocalDateTime.now().format(ID);
        // JFR flush + writing take ~0.1-1 s: never on the server thread
        writer = Thread.ofPlatform().name("DreamProfiler-writer").daemon(false).start(() -> {
            final long t0 = System.nanoTime();
            try {
                current.close();
                final Path file = ReportWriter.write(current, FOLDER, id);
                LOGGER.info("Profiler report {} written ({} KB, {} ms)", file, Files.size(file) / 1024, (System.nanoTime() - t0) / 1_000_000L);
                prune();
            } catch (final Exception ex) {
                LOGGER.error("Could not write the profiler report", ex);
            }
        });
        return id;
    }

    /** Server stopping: write the running session and wait for it, then close the viewer. */
    public static void shutdown() {
        final ProfilerSession current = session;
        if (current != null) {
            current.stopReason = "server stopping";
            stop();
            final Thread writer = DreamProfiler.writer;
            if (writer != null) {
                try {
                    writer.join(30_000L);
                } catch (final InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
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

    private static void prune() throws IOException {
        final List<String> all = reports();
        for (int i = Math.max(1, GlobalSettings.INSTANCE.profilerKeepReports); i < all.size(); i++) {
            Files.deleteIfExists(FOLDER.resolve(all.get(i) + ".json.gz"));
        }
    }
}
