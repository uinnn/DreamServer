package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;

/**
 * Times the server thread stopped to wait: files, network (databases), sleeps and locks of other threads. The JVM only
 * reports waits above a limit, so short ones cost nothing. Native database drivers (SQLite) read files on their own and
 * are not seen here.
 */
final class BlockingStats {

    private static final int MAX = 500;
    private static final int FRAMES = 24;
    private static final Pattern REGION = Pattern.compile("[rc]\\.-?\\d+\\.-?\\d+\\.");

    private static final class Wait extends ServerTimings.Stat {
        final String kind, target;
        final List<String> stack;
        final long firstMs;

        Wait(final String kind, final String target, final List<String> stack, final long firstMs) {
            this.kind = kind;
            this.target = target;
            this.stack = stack;
            this.firstMs = firstMs;
        }
    }

    private final Map<String, Wait> waits = new HashMap<>(); // guarded by this
    private final long startMillis;

    BlockingStats(final RecordingStream stream, final long startMillis) {
        this.startMillis = startMillis;
        this.enable(stream, "jdk.FileRead", "read", 1);
        this.enable(stream, "jdk.FileWrite", "write", 1);
        this.enable(stream, "jdk.FileForce", "sync", 1);
        this.enable(stream, "jdk.SocketRead", "network", 1);
        this.enable(stream, "jdk.SocketWrite", "network", 1);
        this.enable(stream, "jdk.ThreadSleep", "sleep", 1);
        // every idle pool thread parks: only long waits, to keep this cheap
        this.enable(stream, "jdk.ThreadPark", "wait", 20);
        this.enable(stream, "jdk.JavaMonitorWait", "wait", 20);
    }

    private void enable(final RecordingStream stream, final String event, final String kind, final long limitMs) {
        stream.enable(event).withThreshold(Duration.ofMillis(limitMs)).withStackTrace();
        stream.onEvent(event, e -> this.add(kind, e));
    }

    private void add(final String kind, final RecordedEvent event) {
        final RecordedThread thread = event.hasField("eventThread") ? event.getThread("eventThread") : null;
        if (thread == null || !ProfilerSession.SERVER_THREAD.equals(thread.getJavaName()) || event.getStackTrace() == null) return;
        final List<String> stack = new ArrayList<>(FRAMES);
        for (final RecordedFrame frame : event.getStackTrace().getFrames()) {
            if (!frame.isJavaFrame()) continue;
            final String name = ProfilerSession.frameName(frame);
            if (stack.size() < FRAMES && !name.startsWith("java.") && !name.startsWith("jdk.") && !name.startsWith("sun.")) stack.add(name);
        }
        // the server itself resting between ticks
        if (kind.equals("wait") && !stack.isEmpty() && stack.get(0).startsWith("net.minecraft.server.MinecraftServer.")) return;
        final String target = target(event);
        final String key = kind + "|" + target + "|" + stack;
        synchronized (this) {
            Wait wait = this.waits.get(key);
            if (wait == null) {
                if (this.waits.size() >= MAX) return;
                this.waits.put(key, wait = new Wait(kind, target, stack, event.getStartTime().toEpochMilli() - this.startMillis));
            }
            wait.add(event.getDuration().toNanos());
        }
    }

    private static String target(final RecordedEvent event) {
        if (event.hasField("path")) {
            final String path = event.getString("path");
            if (path == null) return "";
            try {
                final Path root = Path.of("").toAbsolutePath(), file = Path.of(path).toAbsolutePath();
                final String shown = (file.startsWith(root) ? root.relativize(file) : file.getFileName()).toString().replace('\\', '/');
                return REGION.matcher(shown).replaceAll("*.");
            } catch (final RuntimeException ex) {
                return "?";
            }
        }
        if (event.hasField("host")) {
            final String host = event.getString("host");
            return (host == null || host.isEmpty() ? event.getString("address") : host) + ":" + event.getInt("port");
        }
        return "";
    }

    /** [kind, target, nanos, times, longest, first time in ms, [frames, leaf first]]. */
    synchronized void write(final JsonWriter w) throws IOException {
        final List<Wait> list = new ArrayList<>(this.waits.values());
        list.sort((a, b) -> Long.compare(b.nanos, a.nanos));
        w.name("blocking").beginArray();
        for (int i = 0; i < Math.min(200, list.size()); i++) {
            final Wait wait = list.get(i);
            w.beginArray().value(wait.kind).value(wait.target).value(wait.nanos).value(wait.calls).value(wait.max).value(wait.firstMs).beginArray();
            for (final String frame : wait.stack) w.value(frame);
            w.endArray().endArray();
        }
        w.endArray();
    }
}
