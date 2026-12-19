package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;

/** Every event fired on the measured ticks (who fires it, how often it is cancelled) and the cost of each plugin per second. */
final class EventStats {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final String[] PLUMBING = {"io.papermc.paper.plugin.", "org.bukkit.plugin.", "org.bukkit.event.", "org.bukkit.craftbukkit.event.", "com.dreamserver.profiler."};

    static final class EventStat extends ServerTimings.Stat {
        final String name, type;
        final boolean async;
        long cancelled;
        long callersSeen;
        /** "class.method" + tab + plugin ("" = nobody) -> times seen; the stack is read on some of the calls only. */
        final Object2LongOpenHashMap<String> callers = new Object2LongOpenHashMap<>();

        EventStat(final Event event) {
            this.name = event.getEventName();
            this.type = event.getClass().getName();
            this.async = event.isAsynchronous();
        }
    }

    /** Microseconds per measured tick, one value per second since {@link #first}. */
    private static final class PluginSeries {
        final IntArrayList values = new IntArrayList();
        int first;
        long nanos;
    }

    private final Map<Class<?>, EventStat> sync = new IdentityHashMap<>(); // server thread
    private final Map<Class<?>, EventStat> async = new IdentityHashMap<>(); // guarded by itself
    private final Map<Plugin, PluginSeries> plugins = new IdentityHashMap<>(); // server thread
    private int second;
    private long ticksAtSecond;

    void event(final Event event, final long dt) {
        if (!event.isAsynchronous()) {
            add(this.sync, event, dt);
            return;
        }
        synchronized (this.async) {
            add(this.async, event, dt);
        }
    }

    private static void add(final Map<Class<?>, EventStat> map, final Event event, final long dt) {
        EventStat stat = map.get(event.getClass());
        if (stat == null) map.put(event.getClass(), stat = new EventStat(event));
        stat.add(dt);
        if (DreamProfiler.eventCancelled(event)) stat.cancelled++;
        if (stat.calls <= 8 || (stat.calls & 63) == 0) {
            stat.callersSeen++;
            if (stat.callers.size() < 200) stat.callers.addTo(caller(), 1L);
        }
    }

    static boolean cancelled(final Event event) {
        return event instanceof final Cancellable c && c.isCancelled();
    }

    /** The code that fired the event, and the closest plugin on the stack that led to it. */
    private static String caller() {
        return WALKER.walk(frames -> {
            String source = null, plugin = "";
            for (final var it = frames.limit(80).iterator(); it.hasNext(); ) {
                final StackWalker.StackFrame frame = it.next();
                final ClassLoader loader = frame.getDeclaringClass().getClassLoader();
                if (source == null && !plumbing(frame.getClassName())) source = frame.getClassName() + "." + frame.getMethodName();
                if (loader instanceof final ConfiguredPluginClassLoader owned && owned.getPlugin() != null) {
                    plugin = owned.getPlugin().getName();
                    break;
                }
            }
            return (source == null ? "?" : source) + "\t" + plugin;
        });
    }

    private static boolean plumbing(final String type) {
        for (final String prefix : PLUMBING) if (type.startsWith(prefix)) return true;
        return false;
    }

    /** Main thread work of a plugin: a listener or a task. */
    void plugin(final Plugin plugin, final long dt) {
        PluginSeries series = this.plugins.get(plugin);
        if (series == null) {
            this.plugins.put(plugin, series = new PluginSeries());
            series.first = this.second;
        }
        series.nanos += dt;
    }

    /** One second passed (server thread). */
    synchronized void second(final long sampledTicks) {
        final long ticks = sampledTicks - this.ticksAtSecond;
        for (final PluginSeries series : this.plugins.values()) {
            series.values.add(ticks == 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, series.nanos / 1000 / ticks)); // -1: no tick measured
            series.nanos = 0;
        }
        this.ticksAtSecond = sampledTicks;
        this.second++;
    }

    synchronized void write(final JsonWriter w) throws IOException {
        final List<EventStat> events = new ArrayList<>(this.sync.values());
        synchronized (this.async) {
            events.addAll(this.async.values());
            events.sort((a, b) -> Long.compare(b.nanos, a.nanos));
            w.name("events").beginArray();
            for (int i = 0; i < Math.min(600, events.size()); i++) {
                final EventStat e = events.get(i);
                w.beginArray().value(e.name).value(e.type).value(e.async).value(e.nanos).value(e.calls).value(e.max).value(e.cancelled).value(e.callersSeen);
                w.beginArray();
                final List<Object2LongOpenHashMap.Entry<String>> callers = new ArrayList<>(e.callers.object2LongEntrySet());
                callers.sort((a, b) -> Long.compare(b.getLongValue(), a.getLongValue()));
                for (int k = 0; k < Math.min(20, callers.size()); k++) {
                    final String[] parts = callers.get(k).getKey().split("\t", -1);
                    w.beginArray().value(parts[0]).value(parts[1]).value(callers.get(k).getLongValue()).endArray();
                }
                w.endArray().endArray();
            }
            w.endArray();
        }
        w.name("pluginSeconds").beginArray();
        for (final Map.Entry<Plugin, PluginSeries> e : this.plugins.entrySet()) {
            w.beginArray().value(e.getKey().getName()).value(e.getValue().first).beginArray();
            for (int i = 0; i < e.getValue().values.size(); i++) w.value(e.getValue().values.getInt(i));
            w.endArray().endArray();
        }
        w.endArray();
    }
}
