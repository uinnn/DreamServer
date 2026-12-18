package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Collection;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;

/** Decisions behind the {@code network.*} settings; all of them are off by default. */
public final class NetworkOptions {

    private NetworkOptions() {
    }

    /** Writes all values in one copy, the same bytes as writeLong one by one. False when the buffer has no plain array. */
    public static boolean writeLongs(final io.netty.buffer.ByteBuf output, final long[] longs) {
        if (!output.hasArray()) return false;
        final int size = longs.length << 3;
        output.ensureWritable(size); // may change the array
        final int index = output.writerIndex();
        java.nio.ByteBuffer.wrap(output.array(), output.arrayOffset() + index, size).asLongBuffer().put(longs); // big endian, as netty
        output.writerIndex(index + size);
        return true;
    }

    /**
     * Compressing costs time and only pays off on slow links. The address is that of the socket, not the one a proxy
     * forwards, so a proxy on the same machine or network is recognised.
     */
    public static boolean skipCompression(final Connection connection) {
        final String mode = GlobalSettings.INSTANCE.networkUncompressed;
        if (mode.equals("none") || connection.channel == null || !(connection.channel.remoteAddress() instanceof final InetSocketAddress remote)) return false;
        return matches(mode, remote.getAddress());
    }

    static boolean matches(final String mode, final InetAddress address) {
        if (address == null) return false;
        if (address.isLoopbackAddress()) return mode.equals("loopback") || mode.equals("private");
        return mode.equals("private") && (address.isSiteLocalAddress() || address.isLinkLocalAddress() || uniqueLocal(address));
    }

    /** fc00::/7, the private addresses of IPv6. */
    private static boolean uniqueLocal(final InetAddress address) {
        final byte[] raw = address.getAddress();
        return raw.length == 16 && (raw[0] & 0xFE) == 0xFC;
    }

    /**
     * Whether a mob can be sent less often: every viewer is far, or nobody sees it. Nothing is lost, the next packet
     * carries the whole movement. Players, riders, mounts and the dragon always keep their pace.
     */
    public static boolean sendLessOften(final Entity entity, final Collection<ServerPlayerConnection> viewers) {
        final int far = GlobalSettings.INSTANCE.networkFarDistance;
        if (far <= 0 || !(entity instanceof Mob) || entity instanceof EnderDragon || entity.isVehicle() || entity.isPassenger()) return false;
        final double limit = (double) far * far;
        for (final ServerPlayerConnection viewer : viewers) {
            if (viewer.getPlayer().distanceToSqr(entity) < limit) return false;
        }
        return true;
    }
}
