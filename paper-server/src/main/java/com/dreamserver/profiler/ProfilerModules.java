package com.dreamserver.profiler;

import com.dreamserver.api.profiler.ProfilerModule;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The modules plugins registered, what they say about themselves and how they are written in a report. */
public final class ProfilerModules {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final Pattern SECRET = Pattern.compile("(?i)(pass|secret|token|api.?key|auth)");
    private static final int MAX_FACTS = 80;
    private static final int MAX_TEXT = 500;
    private static final Map<String, Module> MODULES = new ConcurrentSkipListMap<>();

    private ProfilerModules() {
    }

    public static void install() {
        if (!ProfilerModule.available()) ProfilerModule.Holder.set(ProfilerModules::create);
    }

    static ProfilerModule create(final Plugin plugin, final String id, final String title) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("ids use a-z, 0-9, _ and -: " + id);
        final Module before = MODULES.get(id);
        if (before != null && before.plugin.isEnabled() && !before.plugin.getName().equals(plugin.getName())) {
            throw new IllegalArgumentException(id + " belongs to " + before.plugin.getName());
        }
        final Module module = new Module(plugin, id, title);
        MODULES.put(id, module);
        return module;
    }

    private record Explained(String name, String meaning, @Nullable String normal, @Nullable String reduce) {
    }

    private record Limit(String name, double limit, String fix) {
    }

    private record Gauge(String name, String unit, DoubleSupplier value) {
    }

    private record CpuPart(String label, List<String> code) {
    }

    private static final class Module implements ProfilerModule {
        private final Plugin plugin;
        private final String id;
        private final String title;
        private volatile String about = "";
        private volatile @Nullable List<String> per;
        private volatile @Nullable Supplier<? extends Map<String, ?>> context;
        private final List<Explained> explained = new CopyOnWriteArrayList<>();
        private final List<Limit> limits = new CopyOnWriteArrayList<>();
        private final List<Gauge> gauges = new CopyOnWriteArrayList<>();
        private final List<CpuPart> cpu = new CopyOnWriteArrayList<>();
        private volatile boolean failed;

        private Module(final Plugin plugin, final String id, final String title) {
            this.plugin = plugin;
            this.id = id;
            this.title = title;
        }

        private void fail(final Throwable ex) {
            if (this.failed) return;
            this.failed = true;
            LOGGER.error("Profiler module {} of {} turned off after an error", this.id, this.plugin.getName(), ex);
        }

        @Override
        public void unregister() {
            MODULES.remove(this.id, this);
        }

        @Override
        public ProfilerModule about(final String text) {
            this.about = text;
            return this;
        }

        @Override
        public ProfilerModule per(final String counter, final String label) {
            this.per = List.of(counter, label);
            return this;
        }

        @Override
        public ProfilerModule explain(final String name, final String meaning, final @Nullable String normal, final @Nullable String reduce) {
            this.explained.add(new Explained(name, meaning, normal, reduce));
            return this;
        }

        @Override
        public ProfilerModule warnAbove(final String name, final double limit, final String fix) {
            if (!Double.isFinite(limit)) throw new IllegalArgumentException("limit: " + limit);
            this.limits.add(new Limit(name, limit, fix));
            return this;
        }

        @Override
        public ProfilerModule context(final Supplier<? extends Map<String, ?>> facts) {
            this.context = facts;
            return this;
        }

        @Override
        public ProfilerModule gauge(final String name, final String unit, final DoubleSupplier value) {
            this.gauges.add(new Gauge(name, unit, value));
            return this;
        }

        @Override
        public ProfilerModule cpu(final String label, final String... packagesOrClasses) {
            this.cpu.add(new CpuPart(label, List.of(packagesOrClasses)));
            return this;
        }

        private ModuleStats.@Nullable Data data() {
            final ModuleStats stats = DreamProfiler.modules();
            return stats == null || this.failed ? null : stats.data(this.id);
        }

        @Override
        public boolean recording() {
            return !this.failed && DreamProfiler.modules() != null;
        }

        @Override
        public void push(final String stage) {
            final ModuleStats.Data data = this.data();
            if (data != null) data.push(stage);
        }

        @Override
        public void pop(final String stage) {
            final ModuleStats.Data data = this.data();
            if (data != null) data.pop(stage, System.nanoTime());
        }

        @Override
        public void count(final String counter, final long amount) {
            final ModuleStats.Data data = this.data();
            if (data != null) data.count(counter, amount);
        }

        @Override
        public void group(final String kind, final String name, final long nanos) {
            final ModuleStats.Data data = this.data();
            if (data != null) data.group(kind, name, nanos);
        }
    }

    /** Values of the gauges during one recording: {sum, count, min, max, last}. */
    static final class Gauges {
        private final Map<String, Map<String, double[]>> values = new HashMap<>();

        /** Once per second, on the server thread. */
        synchronized void sample() {
            for (final Module module : MODULES.values()) {
                if (module.failed || !module.plugin.isEnabled()) continue;
                for (final Gauge gauge : module.gauges) {
                    final double value;
                    try {
                        value = gauge.value.getAsDouble();
                    } catch (final RuntimeException | LinkageError ex) { // code of a plugin
                        module.fail(ex);
                        break;
                    }
                    if (!Double.isFinite(value)) continue;
                    final double[] v = this.values.computeIfAbsent(module.id, k -> new HashMap<>())
                        .computeIfAbsent(gauge.name, k -> new double[] {0, 0, value, value, value});
                    v[0] += value;
                    v[1]++;
                    v[2] = Math.min(v[2], value);
                    v[3] = Math.max(v[3], value);
                    v[4] = value;
                }
            }
        }

        private synchronized double @Nullable [] of(final String module, final String gauge) {
            final double[] v = this.values.getOrDefault(module, Map.of()).get(gauge);
            return v == null ? null : v.clone();
        }
    }

    private static String text(final @Nullable Object value) {
        final String s = String.valueOf(value);
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) + "…" : s;
    }

    /** Taken before the module is written, so an error of a plugin cannot leave half a report. */
    private static Map<String, String> facts(final Module module) {
        final Map<String, String> out = new LinkedHashMap<>();
        final Supplier<? extends Map<String, ?>> context = module.context;
        if (context == null || module.failed || !module.plugin.isEnabled()) return out;
        try {
            for (final Map.Entry<String, ?> e : context.get().entrySet()) {
                if (out.size() >= MAX_FACTS) break;
                out.put(text(e.getKey()), SECRET.matcher(e.getKey()).find() ? "<hidden>" : text(e.getValue()));
            }
        } catch (final RuntimeException | LinkageError ex) {
            module.fail(ex);
        }
        return out;
    }

    static void write(final JsonWriter w, final @Nullable ModuleStats stats, final @Nullable Gauges gauges) throws IOException {
        w.name("modules").beginArray();
        for (final Module m : MODULES.values()) {
            final Map<String, String> facts = facts(m);
            w.beginObject();
            w.name("id").value(m.id);
            w.name("title").value(m.title);
            w.name("plugin").value(m.plugin.getName());
            w.name("about").value(m.about);
            if (m.failed) w.name("failed").value(true);
            final List<String> per = m.per;
            if (per != null) w.name("per").beginArray().value(per.get(0)).value(per.get(1)).endArray();
            w.name("context").beginArray();
            for (final Map.Entry<String, String> e : facts.entrySet()) w.beginArray().value(e.getKey()).value(e.getValue()).endArray();
            w.endArray();
            w.name("explain").beginArray();
            for (final Explained e : m.explained) w.beginArray().value(e.name).value(e.meaning).value(e.normal).value(e.reduce).endArray();
            w.endArray();
            w.name("limits").beginArray();
            for (final Limit l : m.limits) w.beginArray().value(l.name).value(l.limit).value(l.fix).endArray();
            w.endArray();
            w.name("cpu").beginArray();
            for (final CpuPart part : m.cpu) {
                w.beginArray().value(part.label).beginArray();
                for (final String code : part.code) w.value(code);
                w.endArray().endArray();
            }
            w.endArray();
            w.name("gauges").beginArray();
            for (final Gauge gauge : m.gauges) {
                final double[] v = gauges == null ? null : gauges.of(m.id, gauge.name);
                if (v != null) w.beginArray().value(gauge.name).value(gauge.unit).value(v[0] / v[1]).value(v[2]).value(v[3]).value(v[4]).endArray();
            }
            w.endArray();
            if (stats != null) marks(w, stats.merged(m.id));
            w.endObject();
        }
        w.endArray();
    }

    private static void marks(final JsonWriter w, final ModuleStats.Data data) throws IOException {
        w.name("stages").beginArray();
        for (final Map.Entry<String, ModuleStats.Node> e : data.root.children.entrySet()) stage(w, e.getKey(), e.getValue());
        w.endArray();
        w.name("counters").beginArray();
        for (final Map.Entry<String, Long> e : data.counters.entrySet()) w.beginArray().value(e.getKey()).value(e.getValue()).endArray();
        w.endArray();
        w.name("groups").beginArray();
        for (final Map.Entry<String, Map<String, ModuleStats.Stat>> group : data.groups.entrySet()) {
            w.beginArray().value(group.getKey()).beginArray();
            for (final Map.Entry<String, ModuleStats.Stat> e : group.getValue().entrySet()) {
                w.beginArray().value(e.getKey());
                stat(w, e.getValue());
                w.endArray();
            }
            w.endArray().endArray();
        }
        w.endArray();
    }

    /** [name, nanos, calls, longest, [stages inside]] */
    private static void stage(final JsonWriter w, final String name, final ModuleStats.Node node) throws IOException {
        w.beginArray().value(name);
        stat(w, node.stat);
        w.beginArray();
        for (final Map.Entry<String, ModuleStats.Node> e : node.children.entrySet()) stage(w, e.getKey(), e.getValue());
        w.endArray().endArray();
    }

    private static void stat(final JsonWriter w, final ModuleStats.Stat stat) throws IOException {
        w.value(stat.nanos).value(stat.calls).value(stat.max);
    }
}
