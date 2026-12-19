package com.dreamserver.profiler;

import com.dreamserver.template.GlobalSettings;
import com.dreamserver.template.TemplateManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Long-term history (profiler.history, off by default): one text line per minute in {@code profiler/history/<UTC day>.csv}
 * and what changed on the server (starts, stops, crashes, plugins, settings, lag reports) in {@code events.jsonl}.
 * The server thread only adds numbers up; files are written by one background thread.
 */
final class History {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    static final Path FOLDER = DreamProfiler.FOLDER.resolve("history");
    private static final Path EVENTS = FOLDER.resolve("events.jsonl");
    private static final Path STATE = FOLDER.resolve("state.json");
    private static final Pattern DAY_FILE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}\\.csv");
    /** Column order of the day files; profiler-web/history.js reads them in this order. */
    static final String COLUMNS = "minute,seconds,tps,tpsMin,mspt,msptMax,slowTicks,heapAvg,heapMin,heapMax,cpu,players,entities,chunks,p99"; // add new ones at the end: old lines stay shorter

    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().name("DreamProfiler-history").daemon(true).unstarted(r));
    private final long maxHeap = Runtime.getRuntime().maxMemory();

    // the running minute (server thread)
    private long minute = -1;
    private int seconds;
    private double tps, tpsMin, mspt, msptMax, heap, heapMin, cpu, entities, chunks;
    private int cpuSeconds;
    private int players;
    private int slowTicks;
    private int[] ticks = new int[1300]; // microseconds of every tick of this minute
    private int tickCount;

    private String template;
    private Map<String, String> settings;
    private final Map<String, String> plugins = new TreeMap<>();

    History() {
        this.template = TemplateManager.activeTemplate();
        this.settings = settings();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            if (plugin.isEnabled()) this.plugins.put(plugin.getName(), plugin.getPluginMeta().getVersion());
        }
        final JsonObject state = this.state(true);
        final String version = Bukkit.getVersion();
        this.io.execute(() -> this.guard(() -> this.open(state, version)));
    }

    private interface Job {
        void run() throws IOException;
    }

    private void guard(final Job job) {
        try {
            job.run();
        } catch (final IOException | RuntimeException ex) {
            LOGGER.warn("Profiler history: could not write", ex);
        }
    }

    private static Map<String, String> settings() {
        final Map<String, String> out = new TreeMap<>();
        TemplateManager.resolved().forEach((key, value) -> out.put(key, String.valueOf(value)));
        return out;
    }

    // ------------------------------------------------------------------ server thread

    void tick(final long nanos) {
        if (nanos > 50_000_000L) this.slowTicks++;
        if (this.tickCount < 20_000) { // a sprinting server ticks much faster than 20 times per second
            if (this.tickCount == this.ticks.length) this.ticks = java.util.Arrays.copyOf(this.ticks, this.tickCount * 2);
            this.ticks[this.tickCount++] = (int) Math.min(Integer.MAX_VALUE, nanos / 1000);
        }
    }

    void second(final double[] row) {
        final long now = System.currentTimeMillis() / 60_000L;
        if (now != this.minute) {
            this.flush();
            this.minute = now;
            this.checkSettings();
        }
        this.tpsMin = this.seconds == 0 ? row[1] : Math.min(this.tpsMin, row[1]);
        this.heapMin = this.seconds == 0 ? row[4] : Math.min(this.heapMin, row[4]);
        this.seconds++;
        this.tps += row[1];
        this.mspt += row[2];
        this.msptMax = Math.max(this.msptMax, row[3]);
        this.heap += row[4];
        if (row[6] >= 0) {
            this.cpu += row[6];
            this.cpuSeconds++;
        }
        this.players = Math.max(this.players, (int) row[8]);
        this.entities += row[9];
        this.chunks += row[10];
    }

    private void flush() {
        if (this.seconds == 0) return;
        final double n = this.seconds;
        final long mb = 1L << 20;
        java.util.Arrays.sort(this.ticks, 0, this.tickCount);
        final double p99 = this.tickCount == 0 ? 0 : this.ticks[Math.min(this.tickCount - 1, (int) (this.tickCount * 0.99))] / 1000.0;
        this.tickCount = 0;
        final String line = String.format(Locale.ROOT, "%d,%d,%.2f,%.2f,%.2f,%.1f,%d,%d,%d,%d,%.1f,%d,%d,%d,%.1f%n",
            this.minute, this.seconds, this.tps / n, this.tpsMin, this.mspt / n, this.msptMax, this.slowTicks,
            (long) (this.heap / n) / mb, (long) this.heapMin / mb, this.maxHeap / mb,
            this.cpuSeconds == 0 ? -1 : 100 * this.cpu / this.cpuSeconds, this.players, (long) (this.entities / n), (long) (this.chunks / n), p99);
        final Path file = FOLDER.resolve(Instant.ofEpochSecond(this.minute * 60).atZone(ZoneOffset.UTC).toLocalDate() + ".csv");
        this.io.execute(() -> this.guard(() -> append(file, line)));
        this.seconds = 0;
        this.slowTicks = 0;
        this.players = 0;
        this.cpuSeconds = 0;
        this.tps = this.mspt = this.msptMax = this.heap = this.cpu = this.entities = this.chunks = 0;
    }

    /** dream.yml can be reloaded at any time: note what changed. */
    private void checkSettings() {
        final String active = TemplateManager.activeTemplate();
        final Map<String, String> current = settings();
        if (active.equals(this.template) && current.equals(this.settings)) return;
        final JsonObject event = settingsEvent(this.template, this.settings, active, current);
        this.template = active;
        this.settings = current;
        final JsonObject state = this.state(true);
        this.io.execute(() -> this.guard(() -> {
            event(System.currentTimeMillis(), event);
            save(state);
        }));
    }

    void lag(final String report, final BlackBox.Trigger cause) {
        final JsonObject event = new JsonObject();
        event.addProperty("kind", "lag");
        event.addProperty("report", report);
        event.addProperty("cause", cause.kind());
        event.addProperty("value", cause.value());
        this.io.execute(() -> this.guard(() -> event(System.currentTimeMillis(), event)));
    }

    /** {@code stopping}: the server stops; otherwise the history was only switched off. */
    void close(final boolean stopping) {
        this.flush();
        final JsonObject state = this.state(false);
        this.io.execute(() -> this.guard(() -> {
            final JsonObject event = new JsonObject();
            event.addProperty("kind", stopping ? "stop" : "off");
            event(System.currentTimeMillis(), event);
            save(state);
        }));
        this.io.shutdown();
        if (!stopping) return;
        try {
            this.io.awaitTermination(10, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private JsonObject state(final boolean running) {
        final JsonObject state = new JsonObject();
        state.addProperty("running", running);
        state.addProperty("version", Bukkit.getVersion());
        state.addProperty("java", System.getProperty("java.version"));
        state.addProperty("template", this.template);
        state.add("settings", json(this.settings));
        state.add("plugins", json(this.plugins));
        return state;
    }

    // ------------------------------------------------------------------ history thread

    private void open(final JsonObject state, final String version) throws IOException {
        Files.createDirectories(FOLDER);
        final long now = System.currentTimeMillis();
        this.prune(now);
        JsonObject previous = null;
        if (Files.isRegularFile(STATE)) {
            try {
                previous = JsonParser.parseString(Files.readString(STATE)).getAsJsonObject();
            } catch (final RuntimeException ex) {
                LOGGER.warn("Profiler history: {} is damaged, changes since the last start are unknown", STATE);
            }
        }
        if (previous != null) {
            if (previous.get("running").getAsBoolean()) {
                final JsonObject crash = new JsonObject();
                crash.addProperty("kind", "crash");
                event(lastMinute(now), crash);
            }
            final Map<String, String> before = map(previous.getAsJsonObject("plugins"));
            if (!before.equals(this.plugins)) event(now, pluginEvent(before, this.plugins));
            final String oldTemplate = previous.get("template").getAsString();
            final Map<String, String> oldSettings = map(previous.getAsJsonObject("settings"));
            final String newTemplate = state.get("template").getAsString();
            final Map<String, String> newSettings = map(state.getAsJsonObject("settings"));
            if (!oldTemplate.equals(newTemplate) || !oldSettings.equals(newSettings)) event(now, settingsEvent(oldTemplate, oldSettings, newTemplate, newSettings));
            for (final String key : new String[] {"version", "java"}) {
                final String old = previous.get(key).getAsString();
                final String current = state.get(key).getAsString();
                if (old.equals(current)) continue;
                final JsonObject event = new JsonObject();
                event.addProperty("kind", key);
                event.addProperty("from", old);
                event.addProperty("to", current);
                event(now, event);
            }
        }
        final JsonObject start = new JsonObject();
        start.addProperty("kind", "start");
        start.addProperty("version", version);
        event(now, start);
        save(state);
    }

    /** A crash leaves no event: it happened about when the last minute was written. */
    private static long lastMinute(final long now) throws IOException {
        try (Stream<Path> files = Files.list(FOLDER)) {
            final Path last = files.filter(f -> DAY_FILE.matcher(f.getFileName().toString()).matches()).max(Path::compareTo).orElse(null);
            return last == null ? Files.getLastModifiedTime(STATE).toMillis() : Math.min(now, Files.getLastModifiedTime(last).toMillis());
        }
    }

    private void prune(final long now) throws IOException {
        final int days = Math.max(1, GlobalSettings.INSTANCE.profilerHistoryDays);
        final LocalDate oldest = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().minusDays(days);
        try (Stream<Path> files = Files.list(FOLDER)) {
            for (final Path file : files.toList()) {
                final String name = file.getFileName().toString();
                if (DAY_FILE.matcher(name).matches() && LocalDate.parse(name.substring(0, 10)).isBefore(oldest)) Files.deleteIfExists(file);
            }
        }
        if (!Files.isRegularFile(EVENTS)) return;
        final long limit = oldest.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        final List<String> all = Files.readAllLines(EVENTS, StandardCharsets.UTF_8);
        final List<String> kept = all.stream().filter(line -> {
            try {
                return JsonParser.parseString(line).getAsJsonObject().get("t").getAsLong() >= limit;
            } catch (final RuntimeException ex) {
                return false; // blank or half-written line
            }
        }).toList();
        if (kept.size() != all.size()) replace(EVENTS, kept.isEmpty() ? "" : String.join("\n", kept) + "\n");
    }

    private static JsonObject pluginEvent(final Map<String, String> before, final Map<String, String> after) {
        final JsonArray added = new JsonArray();
        final JsonArray removed = new JsonArray();
        final JsonArray updated = new JsonArray();
        after.forEach((name, version) -> {
            final String old = before.get(name);
            if (old == null) added.add(name + " " + version);
            else if (!old.equals(version)) updated.add(name + " " + old + " → " + version);
        });
        before.forEach((name, version) -> {
            if (!after.containsKey(name)) removed.add(name + " " + version);
        });
        final JsonObject event = new JsonObject();
        event.addProperty("kind", "plugins");
        event.add("added", added);
        event.add("removed", removed);
        event.add("updated", updated);
        return event;
    }

    private static JsonObject settingsEvent(final String oldTemplate, final Map<String, String> before, final String newTemplate, final Map<String, String> after) {
        final JsonObject event = new JsonObject();
        event.addProperty("kind", "settings");
        if (!oldTemplate.equals(newTemplate)) {
            event.addProperty("from", oldTemplate);
            event.addProperty("to", newTemplate);
        }
        final JsonArray changes = new JsonArray();
        int total = 0;
        final TreeSet<String> keys = new TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (final String key : keys) {
            final String old = before.get(key);
            final String current = after.get(key);
            if (java.util.Objects.equals(old, current)) continue;
            if (total++ < 20) changes.add(key + ": " + (old == null ? "default" : old) + " → " + (current == null ? "default" : current));
        }
        event.add("changes", changes);
        event.addProperty("total", total);
        return event;
    }

    private static JsonObject json(final Map<String, String> map) {
        final JsonObject out = new JsonObject();
        map.forEach(out::addProperty);
        return out;
    }

    private static Map<String, String> map(final JsonObject json) {
        final Map<String, String> out = new TreeMap<>();
        for (final Map.Entry<String, JsonElement> e : json.entrySet()) out.put(e.getKey(), e.getValue().getAsString());
        return out;
    }

    private static void event(final long time, final JsonObject event) throws IOException {
        event.addProperty("t", time);
        append(EVENTS, event + "\n");
    }

    /** Appends whole lines; a line cut by a crash is closed first so it cannot swallow the next one. */
    private static void append(final Path file, final String text) throws IOException {
        String prefix = "";
        if (Files.isRegularFile(file) && Files.size(file) > 0) {
            try (java.nio.channels.SeekableByteChannel channel = Files.newByteChannel(file)) {
                channel.position(channel.size() - 1);
                final java.nio.ByteBuffer last = java.nio.ByteBuffer.allocate(1);
                channel.read(last);
                if (last.get(0) != '\n') prefix = "\n";
            }
        }
        Files.writeString(file, prefix + text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static void save(final JsonObject state) throws IOException {
        replace(STATE, state.toString());
    }

    private static void replace(final Path file, final String text) throws IOException {
        final Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ------------------------------------------------------------------ viewer threads

    /** The minutes of the last {@code days} days, as written on disk (header line first). */
    static String minutes(final int days) throws IOException {
        final StringBuilder out = new StringBuilder(COLUMNS).append('\n');
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int i = days; i >= 0; i--) {
            final Path file = FOLDER.resolve(today.minusDays(i) + ".csv");
            if (Files.isRegularFile(file)) out.append(Files.readString(file, StandardCharsets.UTF_8)).append('\n');
        }
        return out.toString();
    }

    static String events() throws IOException {
        return Files.isRegularFile(EVENTS) ? Files.readString(EVENTS, StandardCharsets.UTF_8) : "";
    }
}
