package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.scheduler.BukkitTask;
import org.jspecify.annotations.Nullable;

/** What each plugin is and what it has registered: commands, event handlers, tasks waiting and chunks kept loaded. */
final class PluginFacts {

    private static final int MAX_HANDLERS = 600;

    /** Parts that only the server thread may read; taken when the recording stops. */
    private final Map<String, TreeSet<String>> commands = new HashMap<>();
    private final Map<String, Integer> chunks = new HashMap<>();

    /** Server thread. */
    static @Nullable PluginFacts collect() {
        if (!Bukkit.isPrimaryThread()) return null;
        final PluginFacts facts = new PluginFacts();
        try {
            for (final Command command : new ArrayList<>(Bukkit.getCommandMap().getKnownCommands().values())) {
                if (!(command instanceof final PluginIdentifiableCommand owned) || owned.getPlugin() == null) continue;
                final String name = command.getName();
                facts.commands.computeIfAbsent(owned.getPlugin().getName(), k -> new TreeSet<>()).add(name.substring(name.indexOf(':') + 1));
            }
            for (final World world : Bukkit.getWorlds()) {
                for (final Map.Entry<Plugin, Collection<org.bukkit.Chunk>> e : world.getPluginChunkTickets().entrySet()) {
                    facts.chunks.merge(e.getKey().getName(), e.getValue().size(), Integer::sum);
                }
            }
        } catch (final RuntimeException ex) { // a plugin's own command map or command may fail
            org.slf4j.LoggerFactory.getLogger("DreamProfiler").warn("Could not read all plugin commands and chunks", ex);
        }
        return facts;
    }

    static void write(final JsonWriter w, final @Nullable PluginFacts facts) throws IOException {
        final Map<Plugin, int[]> tasks = new IdentityHashMap<>(); // {repeating or delayed on the main thread, async}
        for (final BukkitTask task : Bukkit.getScheduler().getPendingTasks()) {
            if (task.getOwner() != null) tasks.computeIfAbsent(task.getOwner(), k -> new int[2])[task.isSync() ? 0 : 1]++;
        }
        w.name("plugins").beginArray();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            final PluginMeta meta = plugin.getPluginMeta();
            w.beginObject();
            w.name("name").value(plugin.getName());
            w.name("version").value(meta.getVersion());
            w.name("enabled").value(plugin.isEnabled());
            w.name("main").value(meta.getMainClass());
            if (meta.getDescription() != null) w.name("description").value(meta.getDescription());
            if (meta.getWebsite() != null) w.name("website").value(meta.getWebsite());
            if (meta.getAPIVersion() != null) w.name("api").value(meta.getAPIVersion());
            strings(w, "authors", meta.getAuthors());
            strings(w, "depend", meta.getPluginDependencies());
            strings(w, "softDepend", meta.getPluginSoftDependencies());
            final int[] waiting = tasks.getOrDefault(plugin, new int[2]);
            w.name("pendingTasks").beginArray().value(waiting[0]).value(waiting[1]).endArray();
            if (facts != null) {
                strings(w, "commands", facts.commands.getOrDefault(plugin.getName(), new TreeSet<>()));
                w.name("chunkTickets").value(facts.chunks.getOrDefault(plugin.getName(), 0));
            }
            handlers(w, plugin);
            w.endObject();
        }
        w.endArray();
    }

    private static void strings(final JsonWriter w, final String name, final Collection<String> values) throws IOException {
        w.name(name).beginArray();
        for (final String value : values) w.value(value);
        w.endArray();
    }

    /** [event, listener class, method, priority, ignoreCancelled] of every {@code @EventHandler} registered now. */
    private static void handlers(final JsonWriter w, final Plugin plugin) throws IOException {
        final List<RegisteredListener> registered = HandlerList.getRegisteredListeners(plugin);
        final Map<Listener, Boolean> seen = new IdentityHashMap<>();
        w.name("listeners").value(registered.size());
        w.name("handlers").beginArray();
        int left = MAX_HANDLERS;
        for (final RegisteredListener registration : registered) {
            final Listener listener = registration.getListener();
            if (seen.put(listener, Boolean.TRUE) != null) continue;
            final Map<String, Method> methods = new HashMap<>();
            for (Class<?> type = listener.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                try {
                    for (final Method method : type.getDeclaredMethods()) methods.putIfAbsent(method.getName() + java.util.Arrays.toString(method.getParameterTypes()), method);
                } catch (final LinkageError ignored) { // refers to a class of a plugin that is not installed
                }
            }
            for (final Method method : methods.values()) {
                final EventHandler annotation = method.getAnnotation(EventHandler.class);
                if (annotation == null || method.isBridge() || method.getParameterCount() != 1 || !Event.class.isAssignableFrom(method.getParameterTypes()[0])) continue;
                if (left-- <= 0) break;
                w.beginArray().value(method.getParameterTypes()[0].getSimpleName()).value(listener.getClass().getName()).value(method.getName())
                    .value(annotation.priority().name()).value(annotation.ignoreCancelled()).endArray();
            }
        }
        w.endArray();
    }
}
