package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Report format (version 1): one gzip-compressed JSON document, served to the browser as is (Content-Encoding: gzip,
 * so the browser inflates it natively). Field names are short to keep it small; profiler-web/app.js reads it.
 */
final class ReportWriter {

    static final int VERSION = 1;
    private static final Pattern SECRET = Pattern.compile("(?i)(pass|secret|token|key|auth)");

    private ReportWriter() {
    }

    static Path write(final ProfilerSession s, final Path folder, final String id) throws IOException {
        Files.createDirectories(folder);
        final Path file = folder.resolve(id + ".json.gz");
        final Path temp = folder.resolve(id + ".json.gz.tmp");
        try (JsonWriter w = new JsonWriter(new OutputStreamWriter(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)), 1 << 16), StandardCharsets.UTF_8))) {
            w.beginObject();
            w.name("version").value(VERSION);
            w.name("id").value(id);
            meta(w, s);
            system(w);
            plugins(w);
            worlds(w);
            ticks(w, s);
            synchronized (s) {
                seconds(w, s);
                gc(w, s);
                trees(w, s);
                allocations(w, s);
                locks(w, s);
                spikeTraces(w, s);
            }
            w.endObject();
        }
        Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return file;
    }

    private static void meta(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("meta").beginObject();
        w.name("start").value(s.startMillis);
        w.name("durationMs").value(s.elapsedNanos() / 1_000_000L);
        w.name("startedBy").value(s.startedBy);
        w.name("stopReason").value(s.stopReason);
        w.name("intervalMs").value(s.intervalMillis);
        w.name("server").value(Bukkit.getVersion());
        w.name("bukkit").value(Bukkit.getBukkitVersion());
        w.name("template").value(com.dreamserver.template.TemplateManager.activeTemplate());
        w.name("players").value(Bukkit.getOnlinePlayers().size());
        w.name("maxPlayers").value(Bukkit.getMaxPlayers());
        w.name("viewDistance").value(Bukkit.getViewDistance());
        w.name("simulationDistance").value(Bukkit.getSimulationDistance());
        w.endObject();
    }

    private static void system(final JsonWriter w) throws IOException {
        final RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        final Runtime rt = Runtime.getRuntime();
        w.name("system").beginObject();
        w.name("java").value(System.getProperty("java.version"));
        w.name("vendor").value(System.getProperty("java.vendor"));
        w.name("vm").value(System.getProperty("java.vm.name"));
        w.name("os").value(System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")");
        w.name("cores").value(rt.availableProcessors());
        w.name("maxHeap").value(rt.maxMemory());
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            w.name("memory").value(os.getTotalMemorySize());
            w.name("freeMemory").value(os.getFreeMemorySize());
        }
        w.name("uptimeMs").value(runtime.getUptime());
        w.name("gc").beginArray();
        for (final var bean : ManagementFactory.getGarbageCollectorMXBeans()) w.value(bean.getName());
        w.endArray();
        w.name("flags").beginArray();
        for (final String arg : runtime.getInputArguments()) w.value(SECRET.matcher(arg).find() ? arg.replaceAll("=.*", "=<hidden>") : arg);
        w.endArray();
        w.endObject();
    }

    private static void plugins(final JsonWriter w) throws IOException {
        w.name("plugins").beginArray();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            w.beginObject();
            w.name("name").value(plugin.getName());
            w.name("version").value(plugin.getPluginMeta().getVersion());
            w.name("enabled").value(plugin.isEnabled());
            w.name("main").value(plugin.getPluginMeta().getMainClass());
            w.endObject();
        }
        w.endArray();
    }

    private static void worlds(final JsonWriter w) throws IOException {
        w.name("worlds").beginArray();
        for (final World world : Bukkit.getWorlds()) {
            w.beginObject();
            w.name("name").value(world.getName());
            w.name("env").value(world.getEnvironment().name().toLowerCase(Locale.ROOT));
            w.name("entities").value(world.getEntityCount());
            w.name("tileEntities").value(world.getTileEntityCount());
            w.name("chunks").value(world.getChunkCount());
            w.name("players").value(world.getPlayerCount());
            w.endObject();
        }
        w.endArray();
    }

    private static void ticks(final JsonWriter w, final ProfilerSession s) throws IOException {
        final int n = s.ticks;
        w.name("ticks").beginObject();
        w.name("count").value(n);
        w.name("micros").beginArray();
        for (int i = 0; i < n; i++) w.value(s.tickMicros[i]);
        w.endArray();
        final int[] sorted = Arrays.copyOf(s.tickMicros, n);
        Arrays.sort(sorted);
        w.name("percentiles").beginObject();
        for (final double p : new double[] {50, 90, 95, 99, 99.9, 100}) {
            w.name(p == 100 ? "max" : "p" + (p == Math.rint(p) ? String.valueOf((int) p) : String.valueOf(p))).value(n == 0 ? 0 : sorted[Math.min(n - 1, (int) Math.ceil(p / 100 * n) - 1 < 0 ? 0 : (int) Math.ceil(p / 100 * n) - 1)]);
        }
        w.endObject();
        long sum = 0;
        for (int i = 0; i < n; i++) sum += s.tickMicros[i];
        w.name("avg").value(n == 0 ? 0 : sum / (double) n);
        w.name("spikes").beginArray();
        for (final long[] spike : s.spikes) w.beginArray().value(spike[0]).value(spike[1]).value(spike[2]).endArray();
        w.endArray();
        w.endObject();
    }

    private static void seconds(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("seconds").beginObject();
        w.name("columns").beginArray();
        for (final String c : new String[] {"t", "tps", "msptAvg", "msptMax", "heapUsed", "heapCommitted", "cpuProcess", "cpuMachine", "players", "entities", "chunks", "gcPauseMs"}) w.value(c);
        w.endArray();
        w.name("rows").beginArray();
        for (final double[] row : s.seconds) {
            w.beginArray();
            for (final double v : row) w.value(Math.round(v * 1000) / 1000.0);
            w.endArray();
        }
        w.endArray();
        w.endObject();
    }

    private static void gc(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("gc").beginArray();
        for (int i = 0; i < s.gcs.size(); i++) {
            final double[] g = s.gcs.get(i);
            w.beginObject();
            w.name("t").value(g[0]);
            w.name("name").value(s.gcNames.get(i));
            w.name("cause").value(s.gcCauses.get(i));
            w.name("pauseMs").value(g[1]);
            w.name("longestPauseMs").value(g[2]);
            w.name("durationMs").value(g[3]);
            w.endObject();
        }
        w.endArray();
    }

    private static void trees(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("frames").beginArray();
        for (final String frame : s.frames) w.value(frame);
        w.endArray();
        final List<Map.Entry<String, CallTree>> entries = new ArrayList<>(s.trees.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().samples, a.getValue().samples));
        w.name("threads").beginArray();
        for (final Map.Entry<String, CallTree> entry : entries) {
            final CallTree tree = entry.getValue();
            w.beginObject();
            w.name("name").value(entry.getKey());
            w.name("samples").value(tree.samples);
            w.name("truncated").value(tree.truncated);
            final int[][] nodes = tree.export();
            for (int k = 0; k < 4; k++) {
                w.name(new String[] {"frame", "parent", "total", "self"}[k]).beginArray();
                for (final int v : nodes[k]) w.value(v);
                w.endArray();
            }
            w.endObject();
        }
        w.endArray();
    }

    private static void allocations(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("allocations").beginObject();
        top(w, "byClass", s.allocatedByClass, 200);
        top(w, "byThread", s.allocatedByThread, 100);
        w.endObject();
    }

    private static void top(final JsonWriter w, final String name, final it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap<String> map, final int limit) throws IOException {
        final List<Map.Entry<String, Long>> list = new ArrayList<>(map.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        w.name(name).beginArray();
        for (int i = 0; i < Math.min(limit, list.size()); i++) w.beginArray().value(list.get(i).getKey()).value(list.get(i).getValue()).endArray();
        w.endArray();
    }

    private static void spikeTraces(final JsonWriter w, final ProfilerSession s) throws IOException {
        w.name("spikeTraces").beginArray();
        for (final ProfilerSession.SpikeTrace trace : s.spikeTraces) {
            w.beginObject();
            w.name("tick").value(trace.tick);
            w.name("offsetMs").value(trace.offsetMs);
            w.name("micros").value(trace.micros);
            w.name("samples").value(trace.tree.samples);
            final int[][] nodes = trace.tree.export();
            for (int k = 0; k < 4; k++) {
                w.name(new String[] {"frame", "parent", "total", "self"}[k]).beginArray();
                for (final int v : nodes[k]) w.value(v);
                w.endArray();
            }
            w.endObject();
        }
        w.endArray();
    }

    private static void locks(final JsonWriter w, final ProfilerSession s) throws IOException {
        final List<Map.Entry<String, long[]>> list = new ArrayList<>(s.locks.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
        w.name("locks").beginArray();
        for (int i = 0; i < Math.min(100, list.size()); i++) {
            final long[] v = list.get(i).getValue();
            w.beginArray().value(list.get(i).getKey()).value(v[0]).value(v[1] / 1e6).value(v[2] / 1e6).endArray();
        }
        w.endArray();
    }
}
