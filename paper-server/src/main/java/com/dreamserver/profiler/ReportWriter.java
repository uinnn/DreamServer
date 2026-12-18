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
                if (s.timings != null) timings(w, s.timings, s.startNanos);
                if (s.terrain != null) s.terrain.write(w);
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
        if (s.trigger != null) {
            w.name("trigger").beginObject();
            w.name("kind").value(s.trigger.kind());
            w.name("value").value(s.trigger.value());
            w.name("limit").value(s.trigger.limit());
            w.name("offsetMs").value((s.trigger.tickEnd() - s.startNanos) / 1_000_000L);
            w.endObject();
        }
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

    static void system(final JsonWriter w) throws IOException {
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

    static void plugins(final JsonWriter w) throws IOException {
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

    static void worlds(final JsonWriter w) throws IOException {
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
            // moments as differences: small numbers compress to almost nothing
            w.name("at").beginArray();
            for (int i = 0, last = 0; i < tree.at.size(); i++) {
                w.value(tree.at.getInt(i) - last);
                last = tree.at.getInt(i);
            }
            w.endArray();
            w.name("leaf").beginArray();
            for (int i = 0; i < tree.leaf.size(); i++) w.value(tree.leaf.getInt(i));
            w.endArray();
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

    // ------------------------------------------------------------------ exact server timings (phase 3)

    private static void timings(final JsonWriter w, final ServerTimings t, final long startNanos) throws IOException {
        w.name("timings").beginObject();
        w.name("every").value(t.every);
        w.name("sampledTicks").value(t.sampledTicks);
        final StageProfiler st = t.stages;
        w.name("stages").beginObject();
        w.name("ticks").value(st.ticks);
        final String[] keys = {"name", "parent", "nanos", "calls"};
        for (final String key : keys) {
            w.name(key).beginArray();
            for (int i = 0; i < st.size(); i++) {
                switch (key) {
                    case "name" -> w.value(st.name(i));
                    case "parent" -> w.value(st.parent(i));
                    case "nanos" -> w.value(st.nanos[i]);
                    default -> w.value(st.calls[i]);
                }
            }
            w.endArray();
        }
        w.endObject();

        w.name("worlds").beginArray();
        for (final Map.Entry<net.minecraft.server.level.ServerLevel, ServerTimings.WorldTimings> entry : t.worlds.entrySet()) {
            final ServerTimings.WorldTimings wt = entry.getValue();
            w.beginObject();
            w.name("name").value(entry.getKey().getWorld().getName());
            types(w, "entityTypes", wt.entityTypes);
            types(w, "blockTypes", wt.blockTypes);
            final List<ServerTimings.EntityStat> entities = new ArrayList<>(wt.entities.values());
            entities.sort((a, b) -> Long.compare(b.nanos, a.nanos));
            w.name("entities").beginArray();
            for (int i = 0; i < Math.min(150, entities.size()); i++) {
                final ServerTimings.EntityStat e = entities.get(i);
                w.beginArray().value(ServerTimings.typeName(e.type)).value(e.uuid.toString())
                    .value(Math.round(e.x)).value(Math.round(e.y)).value(Math.round(e.z)).value(e.nanos).value(e.calls).value(e.max).endArray();
            }
            w.endArray();
            w.name("entityCount").value(wt.entities.size());
            final List<Map.Entry<Long, ServerTimings.BlockStat>> blocks = new ArrayList<>(wt.blocks.long2ObjectEntrySet().stream().map(x -> Map.entry(x.getLongKey(), x.getValue())).toList());
            blocks.sort((a, b) -> Long.compare(b.getValue().nanos, a.getValue().nanos));
            w.name("blocks").beginArray();
            for (int i = 0; i < Math.min(150, blocks.size()); i++) {
                final net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(blocks.get(i).getKey());
                final ServerTimings.BlockStat b = blocks.get(i).getValue();
                w.beginArray().value(ServerTimings.typeName(b.type)).value(pos.getX()).value(pos.getY()).value(pos.getZ())
                    .value(b.nanos).value(b.calls).value(b.max).endArray();
            }
            w.endArray();
            w.name("blockCount").value(wt.blocks.size());
            final List<Map.Entry<Long, ServerTimings.ChunkStat>> chunks = new ArrayList<>(ServerTimings.chunks(wt).long2ObjectEntrySet().stream().map(x -> Map.entry(x.getLongKey(), x.getValue())).toList());
            chunks.sort((a, b) -> Long.compare(b.getValue().entityNanos + b.getValue().blockNanos, a.getValue().entityNanos + a.getValue().blockNanos));
            w.name("chunks").beginArray();
            for (int i = 0; i < Math.min(4000, chunks.size()); i++) {
                final long key = chunks.get(i).getKey();
                final ServerTimings.ChunkStat c = chunks.get(i).getValue();
                w.beginArray().value((int) key).value((int) (key >> 32)).value(c.entityNanos).value(c.blockNanos).value(c.entityTicks).value(c.blockTicks);
                w.beginArray();
                final List<Map.Entry<Object, long[]>> inside = new ArrayList<>(c.types.entrySet());
                inside.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
                for (int k = 0; k < Math.min(8, inside.size()); k++) {
                    w.beginArray().value(ServerTimings.typeName(inside.get(k).getKey())).value(inside.get(k).getValue()[0]).value(inside.get(k).getValue()[1]).endArray();
                }
                w.endArray();
                w.endArray();
            }
            w.endArray();
            w.name("newChunks").beginArray();
            synchronized (t.generation) {
                final var created = t.newChunks.get(entry.getKey());
                if (created != null) {
                    int left = 8000;
                    for (final long key : created) {
                        if (left-- == 0) break;
                        w.beginArray().value((int) key).value((int) (key >> 32)).endArray();
                    }
                }
            }
            w.endArray();
            w.endObject();
        }
        w.endArray();

        w.name("newChunkCount").beginObject();
        synchronized (t.generation) {
            for (final var e : t.newChunks.entrySet()) w.name(e.getKey().getWorld().getName()).value(e.getValue().size());
        }
        w.endObject();
        listeners(w, "listeners", t.listeners);
        synchronized (t.asyncListeners) {
            listeners(w, "asyncListeners", t.asyncListeners);
        }
        tasks(w, "tasks", t.tasks);
        synchronized (t.asyncTasks) {
            tasks(w, "asyncTasks", t.asyncTasks);
        }
        ai(w, t);
        w.name("generation").beginObject();
        synchronized (t.generation) {
            for (final Map.Entry<String, ServerTimings.Stat> e : t.generation.entrySet()) {
                w.name(e.getKey()).beginArray().value(e.getValue().nanos).value(e.getValue().calls).value(e.getValue().max).endArray();
            }
        }
        w.endObject();
        t.network.write(w, startNanos);
        w.name("chunkIo").beginObject();
        synchronized (t) {
            for (final Map.Entry<String, ServerTimings.Stat> e : t.chunkIo.entrySet()) {
                w.name(e.getKey()).beginArray().value(e.getValue().nanos).value(e.getValue().calls).value(e.getValue().max).endArray();
            }
        }
        w.endObject();
        w.endObject();
    }

    private static void ai(final JsonWriter w, final ServerTimings t) throws IOException {
        record Row(String mob, ServerTimings.AiStat stat) {
        }
        final List<Row> rows = new ArrayList<>();
        t.ai.forEach((mob, tasks) -> tasks.values().forEach(stat -> rows.add(new Row(ServerTimings.typeName(mob), stat))));
        rows.sort((a, b) -> Long.compare(b.stat.checkNanos + b.stat.runNanos, a.stat.checkNanos + a.stat.runNanos));
        w.name("aiTicks").value(t.aiTicks);
        w.name("ai").beginArray();
        for (int i = 0; i < Math.min(600, rows.size()); i++) {
            final ServerTimings.AiStat s = rows.get(i).stat;
            w.beginArray().value(rows.get(i).mob).value(s.kind).value(s.type.getName().replaceAll("/0x[0-9a-f]+$", ""))
                .value(s.checkNanos).value(s.checks).value(s.runNanos).value(s.runs).value(s.max).endArray();
        }
        w.endArray();
    }

    private static void listeners(final JsonWriter w, final String name, final Map<Object, Map<Class<?>, ServerTimings.ListenerStat>> map) throws IOException {
        final List<ServerTimings.ListenerStat> listeners = new ArrayList<>();
        map.values().forEach(m -> listeners.addAll(m.values()));
        listeners.sort((a, b) -> Long.compare(b.nanos, a.nanos));
        w.name(name).beginArray();
        for (int i = 0; i < Math.min(400, listeners.size()); i++) {
            final ServerTimings.ListenerStat l = listeners.get(i);
            w.beginArray().value(l.plugin).value(l.event).value(l.listener).value(l.priority).value(l.nanos).value(l.calls).value(l.max).endArray();
        }
        w.endArray();
    }

    private static void tasks(final JsonWriter w, final String name, final Map<Object, Map<Object, ServerTimings.TaskStat>> map) throws IOException {
        final List<ServerTimings.TaskStat> tasks = new ArrayList<>();
        map.values().forEach(m -> tasks.addAll(m.values()));
        tasks.sort((a, b) -> Long.compare(b.nanos, a.nanos));
        w.name(name).beginArray();
        for (int i = 0; i < Math.min(300, tasks.size()); i++) {
            final ServerTimings.TaskStat task = tasks.get(i);
            w.beginArray().value(task.plugin).value(task.task).value(task.nanos).value(task.calls).value(task.max).value(task.cpuNanos).endArray();
        }
        w.endArray();
    }

    private static void types(final JsonWriter w, final String name, final Map<Object, ServerTimings.Stat> map) throws IOException {
        final List<Map.Entry<Object, ServerTimings.Stat>> list = new ArrayList<>(map.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue().nanos, a.getValue().nanos));
        w.name(name).beginArray();
        for (final Map.Entry<Object, ServerTimings.Stat> e : list) {
            w.beginArray().value(ServerTimings.typeName(e.getKey())).value(e.getValue().nanos).value(e.getValue().calls).value(e.getValue().max).endArray();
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
