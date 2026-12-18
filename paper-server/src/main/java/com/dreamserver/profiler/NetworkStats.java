package com.dreamserver.profiler;

import com.google.gson.stream.JsonWriter;
import io.netty.channel.Channel;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.network.protocol.PacketType;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

/**
 * Packets and bytes per player while a session records. Sizes are those of the encoded packet, before compression.
 * Packets are counted on the network threads (each connection always uses the same one); names and pings are read once
 * per second on the server thread.
 */
final class NetworkStats {

    /** {packets, bytes}: one direction of one packet type. */
    private static final class Connection {
        final Map<PacketType<?>, long[]> in = new IdentityHashMap<>();
        final Map<PacketType<?>, long[]> out = new IdentityHashMap<>();
        @Nullable String name;
        String world = "";
        int x, z;
        long pingSum;
        int pings, pingMax;
        int seconds;
        /** "world|chunk x|chunk z" -> seconds spent there (server thread). */
        final Map<String, int[]> trail = new HashMap<>();

        synchronized void add(final PacketType<?> type, final int size, final boolean sent) {
            final long[] stat = (sent ? this.out : this.in).computeIfAbsent(type, k -> new long[2]);
            stat[0]++;
            stat[1] += size;
        }

        synchronized void drainTo(final Connection other) {
            this.in.forEach((type, stat) -> merge(other.in, type, stat));
            this.out.forEach((type, stat) -> merge(other.out, type, stat));
        }
    }

    private final Map<Channel, Connection> connections = new ConcurrentHashMap<>();
    /** Connections that never became a player: server list pings, failed logins. */
    private final Connection others = new Connection();
    private final LongAdder inBytes = new LongAdder(), outBytes = new LongAdder(), inPackets = new LongAdder(), outPackets = new LongAdder();
    private long lastIn, lastOut, lastInPackets, lastOutPackets;
    private final List<long[]> seconds = new ArrayList<>(); // {nanoTime, bytes in, bytes out, packets in, packets out}

    private static void merge(final Map<PacketType<?>, long[]> map, final PacketType<?> type, final long[] add) {
        final long[] stat = map.computeIfAbsent(type, k -> new long[2]);
        stat[0] += add[0];
        stat[1] += add[1];
    }

    void packet(final Channel channel, final PacketType<?> type, final int size, final boolean sent) {
        Connection connection = this.connections.get(channel);
        if (connection == null) connection = this.connections.computeIfAbsent(channel, k -> new Connection());
        connection.add(type, size, sent);
        (sent ? this.outBytes : this.inBytes).add(size);
        (sent ? this.outPackets : this.inPackets).increment();
    }

    /** Once per second on the server thread. */
    void second() {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            final net.minecraft.server.network.ServerGamePacketListenerImpl listener = ((CraftPlayer) player).getHandle().connection;
            if (listener == null || listener.connection.channel == null) continue;
            final Connection connection = this.connections.computeIfAbsent(listener.connection.channel, k -> new Connection());
            connection.name = player.getName();
            connection.world = player.getWorld().getName();
            connection.x = player.getLocation().getBlockX();
            connection.z = player.getLocation().getBlockZ();
            final String place = connection.world + "|" + (connection.x >> 4) + "|" + (connection.z >> 4);
            if (connection.trail.size() < 4000 || connection.trail.containsKey(place)) connection.trail.computeIfAbsent(place, k -> new int[1])[0]++;
            final int ping = player.getPing();
            connection.pingSum += ping;
            connection.pings++;
            connection.pingMax = Math.max(connection.pingMax, ping);
            connection.seconds++;
        }
        this.connections.entrySet().removeIf(entry -> {
            if (entry.getValue().name != null || entry.getKey().isOpen()) return false;
            entry.getValue().drainTo(this.others);
            return true;
        });
        final long in = this.inBytes.sum(), out = this.outBytes.sum(), inCount = this.inPackets.sum(), outCount = this.outPackets.sum();
        this.seconds.add(new long[] {System.nanoTime(), in - this.lastIn, out - this.lastOut, inCount - this.lastInPackets, outCount - this.lastOutPackets});
        this.lastIn = in;
        this.lastOut = out;
        this.lastInPackets = inCount;
        this.lastOutPackets = outCount;
    }

    void write(final JsonWriter w, final long startNanos) throws IOException {
        w.name("network").beginObject();
        w.name("seconds").beginArray();
        for (final long[] row : this.seconds) {
            w.beginArray().value(Math.round((row[0] - startNanos) / 1e6) / 1000.0);
            for (int i = 1; i < row.length; i++) w.value(row[i]);
            w.endArray();
        }
        w.endArray();
        // a player who reconnected has several connections
        final Map<String, List<Connection>> byName = new HashMap<>();
        final List<Connection> unnamed = new ArrayList<>(List.of(this.others));
        for (final Connection c : this.connections.values()) {
            if (c.name == null) unnamed.add(c);
            else byName.computeIfAbsent(c.name, k -> new ArrayList<>()).add(c);
        }
        final Connection total = new Connection();
        w.name("players").beginArray();
        for (final Map.Entry<String, List<Connection>> entry : byName.entrySet()) player(w, entry.getKey(), entry.getValue(), total);
        player(w, null, unnamed, total);
        w.endArray();
        w.name("types").beginArray();
        types(w, total.in, "in", 200);
        types(w, total.out, "out", 200);
        w.endArray();
        w.endObject();
    }

    private static void player(final JsonWriter w, final @Nullable String name, final List<Connection> connections, final Connection total) throws IOException {
        final Connection sum = new Connection();
        Connection last = connections.get(0);
        for (final Connection c : connections) {
            c.drainTo(sum);
            sum.pingSum += c.pingSum;
            sum.pings += c.pings;
            sum.pingMax = Math.max(sum.pingMax, c.pingMax);
            sum.seconds += c.seconds;
            c.trail.forEach((place, seconds) -> sum.trail.computeIfAbsent(place, k -> new int[1])[0] += seconds[0]);
            if (c.seconds > last.seconds) last = c;
        }
        sum.drainTo(total);
        w.beginObject();
        w.name("name").value(name);
        w.name("world").value(last.world);
        w.name("x").value(last.x);
        w.name("z").value(last.z);
        w.name("seconds").value(sum.seconds);
        w.name("ping").value(sum.pings == 0 ? -1 : sum.pingSum / sum.pings);
        w.name("pingMax").value(sum.pings == 0 ? -1 : sum.pingMax);
        for (final boolean out : new boolean[] {false, true}) {
            long packets = 0, bytes = 0;
            for (final long[] stat : (out ? sum.out : sum.in).values()) {
                packets += stat[0];
                bytes += stat[1];
            }
            w.name(out ? "out" : "in").beginArray().value(packets).value(bytes).endArray();
        }
        w.name("trail").beginArray(); // [world, chunk x, chunk z, seconds]
        for (final Map.Entry<String, int[]> e : sum.trail.entrySet()) {
            final String[] parts = e.getKey().split("\\|"); // a world name cannot hold a bar
            w.beginArray().value(parts[0]).value(Integer.parseInt(parts[1])).value(Integer.parseInt(parts[2])).value(e.getValue()[0]).endArray();
        }
        w.endArray();
        w.name("types").beginArray();
        types(w, sum.in, "in", 12);
        types(w, sum.out, "out", 12);
        w.endArray();
        w.endObject();
    }

    private static void types(final JsonWriter w, final Map<PacketType<?>, long[]> map, final String direction, final int limit) throws IOException {
        final List<Map.Entry<PacketType<?>, long[]>> list = new ArrayList<>(map.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            w.beginArray().value(list.get(i).getKey().id().getPath()).value(direction).value(list.get(i).getValue()[0]).value(list.get(i).getValue()[1]).endArray();
        }
    }
}
