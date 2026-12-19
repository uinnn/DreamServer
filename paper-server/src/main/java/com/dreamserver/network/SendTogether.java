package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Writes what the server thread sends to a player in one go (network.send-together). The game already does that while the
 * worlds tick, but not while it handles what players sent: there every packet was its own write to the socket. Nothing waits
 * for a timer: the write happens as soon as the server thread has no more work, and after the packets at the start of a tick.
 * Packets are still prepared at once and in order, only the write is shared.
 */
public final class SendTogether {

    private static final long MAX_WAIT = 2_000_000L; // with work left between two ticks

    private static final List<Connection> WAITING = new ArrayList<>(); // server thread
    private static long since;

    private SendTogether() {
    }

    /** Whether the packet can be sent without a flush, because {@link #flush} follows. The packet itself never waits here. */
    public static boolean hold(final Connection connection) {
        if (!GlobalSettings.INSTANCE.networkSendTogether) return false;
        final MinecraftServer server = MinecraftServer.getServer();
        if (server == null || !server.isSameThread() || !server.isRunning() || !(connection.getPacketListener() instanceof ServerGamePacketListenerImpl)) return false;
        if (!connection.dreamWaiting) {
            connection.dreamWaiting = true;
            if (WAITING.isEmpty()) since = System.nanoTime();
            WAITING.add(connection);
        }
        return true;
    }

    /** Server thread, between two ticks: {@code idle} when there is nothing else to do. */
    public static void betweenTicks(final boolean idle) {
        if (!WAITING.isEmpty() && (idle || System.nanoTime() - since > MAX_WAIT)) flush();
    }

    /** Server thread. */
    public static void flush() {
        for (int i = 0; i < WAITING.size(); i++) {
            final Connection connection = WAITING.get(i);
            connection.dreamWaiting = false;
            if (connection.isConnected()) connection.flushChannel();
        }
        WAITING.clear();
    }
}
