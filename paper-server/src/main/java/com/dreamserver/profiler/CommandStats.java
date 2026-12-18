package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;

/** Every command run while recording (all ticks, not a sample). Only the command name is kept: arguments may hold passwords. */
final class CommandStats {

    private static final int MAX = 2000;

    private static final class CommandStat extends ServerTimings.Stat {
        String plugin = "";
        final Map<String, ServerTimings.Stat> senders = new HashMap<>();
    }

    private final Map<String, CommandStat> commands = new HashMap<>(); // server thread

    void add(final CommandSourceStack source, final String text, final long dt) {
        final int end = text.indexOf(' ');
        String label = (end < 0 ? text : text.substring(0, end)).toLowerCase(Locale.ROOT);
        final Command command = Bukkit.getCommandMap().getCommand(label);
        // a name nobody registered may be a typing mistake such as "/loginpassword": do not keep it
        if (command == null) label = "?";
        else if (label.startsWith("minecraft:")) label = label.substring("minecraft:".length());
        CommandStat stat = this.commands.get(label);
        if (stat == null) {
            if (this.commands.size() >= MAX) return;
            this.commands.put(label, stat = new CommandStat());
            if (command instanceof final PluginIdentifiableCommand owned && owned.getPlugin() != null) stat.plugin = owned.getPlugin().getName();
        }
        stat.add(dt);
        final String sender = source.getEntity() instanceof final ServerPlayer player ? player.getScoreboardName() : kind(source);
        if (stat.senders.size() < MAX || stat.senders.containsKey(sender)) stat.senders.computeIfAbsent(sender, k -> new ServerTimings.Stat()).add(dt);
    }

    /** Names in brackets cannot be player names. */
    private static String kind(final CommandSourceStack source) {
        final Object sender = source.source;
        if (sender instanceof net.minecraft.server.MinecraftServer) return "[console]";
        if (sender instanceof net.minecraft.server.rcon.RconConsoleSource) return "[rcon]";
        final String name = sender.getClass().getName();
        return name.contains("CommandBlock") ? "[command-block]" : source.getEntity() != null ? "[entity]" : "[other]";
    }

    /** [name, plugin, nanos, calls, max, [[sender, nanos, calls, max], ...]]. */
    void write(final JsonWriter w) throws IOException {
        final List<Map.Entry<String, CommandStat>> list = new ArrayList<>(this.commands.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue().nanos, a.getValue().nanos));
        w.name("commands").beginArray();
        for (int i = 0; i < Math.min(300, list.size()); i++) {
            final CommandStat stat = list.get(i).getValue();
            w.beginArray().value(list.get(i).getKey()).value(stat.plugin).value(stat.nanos).value(stat.calls).value(stat.max).beginArray();
            final List<Map.Entry<String, ServerTimings.Stat>> senders = new ArrayList<>(stat.senders.entrySet());
            senders.sort((a, b) -> Long.compare(b.getValue().nanos, a.getValue().nanos));
            for (int k = 0; k < Math.min(50, senders.size()); k++) {
                final ServerTimings.Stat s = senders.get(k).getValue();
                w.beginArray().value(senders.get(k).getKey()).value(s.nanos).value(s.calls).value(s.max).endArray();
            }
            w.endArray().endArray();
        }
        w.endArray();
    }
}
