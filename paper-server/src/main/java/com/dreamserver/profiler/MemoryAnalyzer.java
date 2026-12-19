package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.management.ObjectName;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedObject;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Memory analysis, only on request: counts the live objects of every class twice, some minutes apart, and lets JFR
 * follow objects created in between that are still held at the end, with the chain of references that holds them.
 * Each count makes the JVM collect garbage and pauses the server for a moment, so this never runs by itself.
 */
public final class MemoryAnalyzer {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    static final String SUFFIX = "-mem";
    private static final Pattern LINE = Pattern.compile("\\s*\\d+:\\s+(\\d+)\\s+(\\d+)\\s+(\\S+).*");
    /** Longest time JFR may stop the server to find out who holds the objects. */
    private static final String PATH_CUTOFF = "3 s";

    private record Count(long instances, long bytes) {
    }

    private record Holder(@Nullable String plugin, String type, List<String> chain, String root, List<String> allocation) {
    }

    private static final class HolderStat {
        int samples;
        long oldestMillis;
    }

    public record Status(String startedBy, long elapsedSeconds, long totalSeconds) {
    }

    private static volatile @Nullable Status running;
    private static volatile long startedAt;

    private MemoryAnalyzer() {
    }

    public static @Nullable Status status() {
        final Status current = running;
        return current == null ? null : new Status(current.startedBy, (System.nanoTime() - startedAt) / 1_000_000_000L, current.totalSeconds);
    }

    /** False when an analysis or a recording is already running. {@code done} gets the report id, or null if it failed. */
    public static synchronized boolean start(final String startedBy, final int minutes, final Consumer<@Nullable String> done) {
        if (running != null || DreamProfiler.running()) return false;
        startedAt = System.nanoTime();
        running = new Status(startedBy, 0, minutes * 60L);
        final Map<String, Path> jars = new LinkedHashMap<>();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            try {
                jars.put(plugin.getName(), Path.of(plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI()));
            } catch (final Exception ignored) { // no jar: its classes stay unnamed
            }
        }
        Thread.ofPlatform().name("DreamProfiler-memory").daemon(true).start(() -> {
            String id = null;
            try {
                id = analyze(startedBy, minutes, jars);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (final Throwable ex) {
                LOGGER.error("Memory analysis failed", ex);
            } finally {
                running = null;
            }
            done.accept(id);
        });
        return true;
    }

    private static String analyze(final String startedBy, final int minutes, final Map<String, Path> jars) throws Exception {
        LOGGER.info("Memory analysis started by {}: {} min, with a short pause at the start and at the end", startedBy, minutes);
        final Map<String, String> owners = pluginClasses(jars);
        final long startMillis = System.currentTimeMillis();
        long t0 = System.nanoTime();
        final Map<String, Count> before = histogram();
        final long firstPause = (System.nanoTime() - t0) / 1_000_000L;
        Files.createDirectories(DreamProfiler.FOLDER);
        final Path file = DreamProfiler.FOLDER.resolve("memory.tmp.jfr");
        final Map<Holder, HolderStat> holders = new LinkedHashMap<>();
        final Map<String, Count> after;
        final long secondPause;
        try (Recording recording = new Recording()) {
            recording.enable("jdk.OldObjectSample").withStackTrace().with("cutoff", PATH_CUTOFF);
            recording.setToDisk(true);
            recording.start();
            Thread.sleep(Duration.ofMinutes(minutes));
            t0 = System.nanoTime();
            after = histogram();
            recording.stop(); // looks for the references now
            secondPause = (System.nanoTime() - t0) / 1_000_000L;
            recording.dump(file);
            holders(file, owners, holders);
        } finally {
            Files.deleteIfExists(file);
        }
        final String id = LocalDateTime.now().format(DreamProfiler.ID) + SUFFIX;
        write(id, startedBy, minutes, startMillis, before, after, new long[] {firstPause, secondPause}, owners, holders);
        LOGGER.info("Memory analysis {} written (pauses: {} and {} ms)", id, firstPause, secondPause);
        DreamProfiler.prune();
        return id;
    }

    /** Live objects per class; the JVM collects garbage first, so only what is really held is counted. */
    private static Map<String, Count> histogram() throws Exception {
        final String text = (String) ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] {new String[0]}, new String[] {String[].class.getName()});
        final Map<String, Count> out = new HashMap<>();
        for (final String line : text.split("\n")) {
            final Matcher m = LINE.matcher(line);
            if (!m.matches()) continue;
            // hidden classes (lambdas) of the same place differ only in an address
            final String name = m.group(3).replaceAll("/0x[0-9a-f]+$", "");
            final Count add = new Count(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)));
            out.merge(name, add, (a, b) -> new Count(a.instances + b.instances, a.bytes + b.bytes));
        }
        if (out.isEmpty()) throw new IOException("the JVM returned no class histogram");
        return out;
    }

    /** Every class in every plugin jar -> plugin. A library shaded into two plugins goes to the first one. */
    private static Map<String, String> pluginClasses(final Map<String, Path> jars) {
        final Map<String, String> out = new HashMap<>();
        jars.forEach((plugin, jar) -> {
            if (!Files.isRegularFile(jar)) return;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                for (final ZipEntry entry : (Iterable<ZipEntry>) zip.stream().map(e -> (ZipEntry) e)::iterator) {
                    final String name = entry.getName();
                    if (name.endsWith(".class") && !name.startsWith("META-INF/")) out.putIfAbsent(name.substring(0, name.length() - 6).replace('/', '.'), plugin);
                }
            } catch (final IOException ex) {
                LOGGER.debug("Could not read {}", jar, ex);
            }
        });
        return out;
    }

    private static @Nullable String owner(final Map<String, String> owners, String className) {
        while (className.startsWith("[")) className = className.substring(1);
        if (className.startsWith("L") && className.endsWith(";")) className = className.substring(1, className.length() - 1);
        final int lambda = className.indexOf("$$Lambda");
        return owners.get(lambda < 0 ? className : className.substring(0, lambda));
    }

    private static String typeName(final @Nullable RecordedObject object) {
        final RecordedClass type = object == null ? null : object.getClass("type");
        return type == null ? "?" : type.getName();
    }

    private static void holders(final Path file, final Map<String, String> owners, final Map<Holder, HolderStat> out) throws IOException {
        try (RecordingFile recording = new RecordingFile(file)) {
            while (recording.hasMoreEvents()) {
                final RecordedEvent event = recording.readEvent();
                if (!event.getEventType().getName().equals("jdk.OldObjectSample")) continue;
                RecordedObject object = event.getValue("object");
                if (object == null) continue;
                final String type = typeName(object);
                final List<String> chain = new ArrayList<>();
                String plugin = owner(owners, type);
                int steps = 0;
                while (object != null && steps++ < 200) {
                    final RecordedObject referrer = object.getValue("referrer");
                    if (referrer == null) break;
                    final RecordedObject holder = referrer.getValue("object");
                    final RecordedObject field = referrer.getValue("field");
                    final String holderType = typeName(holder);
                    if (plugin == null) plugin = owner(owners, holderType);
                    final String step = holderType + (field != null ? "." + field.getString("name") : "[]");
                    // long lists and maps repeat the same link over and over
                    if ((chain.isEmpty() || !chain.get(chain.size() - 1).equals(step)) && chain.size() < 24) chain.add(step);
                    object = holder;
                }
                final RecordedObject root = event.getValue("root");
                final String rootText = root == null ? "" : (root.getString("system") + " / " + root.getString("type")
                    + (root.getString("description") == null ? "" : " / " + root.getString("description")));
                final List<String> allocation = new ArrayList<>();
                final RecordedStackTrace trace = event.getStackTrace();
                if (trace != null) for (final RecordedFrame frame : trace.getFrames()) {
                    if (!frame.isJavaFrame()) continue;
                    final String name = ProfilerSession.frameName(frame);
                    if (plugin == null) plugin = owner(owners, frame.getMethod().getType().getName());
                    if (allocation.size() < 8) allocation.add(name);
                }
                final HolderStat stat = out.computeIfAbsent(new Holder(plugin, type, List.copyOf(chain), rootText, List.copyOf(allocation)), k -> new HolderStat());
                stat.samples++;
                if (event.hasField("objectAge")) stat.oldestMillis = Math.max(stat.oldestMillis, event.getDuration("objectAge").toMillis());
            }
        }
    }

    private static void write(final String id, final String startedBy, final int minutes, final long startMillis, final Map<String, Count> before,
                              final Map<String, Count> after, final long[] pauses, final Map<String, String> owners, final Map<Holder, HolderStat> holders) throws IOException {
        final Count none = new Count(0, 0);
        final Set<String> names = new HashSet<>(before.keySet());
        names.addAll(after.keySet());
        final Map<String, long[]> plugins = new LinkedHashMap<>(); // instances before, bytes before, instances after, bytes after
        final long[] total = new long[4];
        for (final String name : names) {
            final Count a = before.getOrDefault(name, none);
            final Count b = after.getOrDefault(name, none);
            final String plugin = owner(owners, name);
            for (final long[] sum : plugin == null ? List.of(total) : List.of(total, plugins.computeIfAbsent(plugin, k -> new long[4]))) {
                sum[0] += a.instances;
                sum[1] += a.bytes;
                sum[2] += b.instances;
                sum[3] += b.bytes;
            }
        }
        final List<String> bySize = new ArrayList<>(names);
        bySize.sort((x, y) -> Long.compare(after.getOrDefault(y, none).bytes, after.getOrDefault(x, none).bytes));
        final List<String> byGrowth = new ArrayList<>(names);
        byGrowth.sort((x, y) -> Long.compare(after.getOrDefault(y, none).bytes - before.getOrDefault(y, none).bytes, after.getOrDefault(x, none).bytes - before.getOrDefault(x, none).bytes));
        final Set<String> kept = new LinkedHashSet<>(bySize.subList(0, Math.min(300, bySize.size())));
        kept.addAll(byGrowth.subList(0, Math.min(150, byGrowth.size())));
        int ofPlugins = 0;
        for (final String name : bySize) if (owner(owners, name) != null && kept.add(name) && ++ofPlugins >= 200) break;

        final Path temp = DreamProfiler.FOLDER.resolve(id + ".json.gz.tmp");
        try (JsonWriter w = new JsonWriter(new OutputStreamWriter(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)), 1 << 16), StandardCharsets.UTF_8))) {
            w.beginObject();
            w.name("version").value(ReportWriter.VERSION);
            w.name("id").value(id);
            w.name("kind").value("memory");
            w.name("meta").beginObject();
            w.name("start").value(startMillis);
            w.name("durationMs").value(System.currentTimeMillis() - startMillis);
            w.name("startedBy").value(startedBy);
            w.name("server").value(Bukkit.getVersion());
            w.endObject();
            ReportWriter.system(w);
            PluginFacts.write(w, null);
            ReportWriter.worlds(w);
            w.name("memory").beginObject();
            w.name("minutes").value(minutes);
            w.name("pausesMs").beginArray().value(pauses[0]).value(pauses[1]).endArray();
            row(w.name("total"), total);
            w.name("byPlugin").beginObject();
            for (final Map.Entry<String, long[]> e : plugins.entrySet()) row(w.name(e.getKey()), e.getValue());
            w.endObject();
            w.name("classes").beginArray();
            for (final String name : kept) {
                final Count a = before.getOrDefault(name, none);
                final Count b = after.getOrDefault(name, none);
                w.beginArray().value(name).value(owner(owners, name)).value(a.instances).value(a.bytes).value(b.instances).value(b.bytes).endArray();
            }
            w.endArray();
            w.name("holders").beginArray();
            final List<Map.Entry<Holder, HolderStat>> list = new ArrayList<>(holders.entrySet());
            list.sort((a, b) -> Integer.compare(b.getValue().samples, a.getValue().samples));
            for (final Map.Entry<Holder, HolderStat> e : list) {
                final Holder h = e.getKey();
                w.beginObject();
                w.name("plugin").value(h.plugin);
                w.name("type").value(h.type);
                w.name("samples").value(e.getValue().samples);
                w.name("ageMs").value(e.getValue().oldestMillis);
                w.name("root").value(h.root);
                w.name("chain").beginArray();
                for (final String step : h.chain) w.value(step);
                w.endArray();
                w.name("allocation").beginArray();
                for (final String frame : h.allocation) w.value(frame);
                w.endArray();
                w.endObject();
            }
            w.endArray();
            w.endObject();
            w.endObject();
        }
        Files.move(temp, DreamProfiler.FOLDER.resolve(id + ".json.gz"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void row(final JsonWriter w, final long[] values) throws IOException {
        w.beginArray();
        for (final long v : values) w.value(v);
        w.endArray();
    }
}
