package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import net.minecraft.server.level.ServerPlayer;

/**
 * Bytes per second of one player (network.max-kb-per-second). Chunks are almost all of the traffic and the only thing
 * that waits: movement, combat, chat and everything else are counted but never held back.
 */
public final class Bandwidth {

    private static final AttributeKey<Bandwidth> KEY = AttributeKey.valueOf("dreamserver:bandwidth");
    private static final int MIN_KB = 32;

    private volatile long sent; // written by the network thread of the connection
    private long seen, last = System.nanoTime();
    private double left; // bytes that may still be sent; negative after sending too much

    private Bandwidth() {
    }

    /** Network thread: real size, after compression. */
    public static void count(final Channel channel, final int bytes) {
        if (GlobalSettings.INSTANCE.networkMaxKb <= 0) return;
        final Bandwidth bandwidth = channel.attr(KEY).get();
        if (bandwidth != null) bandwidth.sent += bytes;
    }

    /** Server thread, once per tick: whether chunks have to wait. */
    public static boolean chunksWait(final ServerPlayer player) {
        final int kb = GlobalSettings.INSTANCE.networkMaxKb;
        if (kb <= 0 || player.connection == null) return false;
        final Channel channel = player.connection.connection.channel;
        if (channel == null) return false;
        Bandwidth bandwidth = channel.attr(KEY).get();
        if (bandwidth == null) channel.attr(KEY).set(bandwidth = new Bandwidth());
        return bandwidth.update(Math.max(MIN_KB, kb) * 1024.0, System.nanoTime(), bandwidth.sent) <= 0;
    }

    /** A quarter of a second may be saved up; at most two seconds of excess are paid back. */
    double update(final double perSecond, final long now, final long total) {
        this.left = Math.min(perSecond / 4, this.left + perSecond * (now - this.last) / 1e9);
        this.last = now;
        this.left = Math.max(-2 * perSecond, this.left - (total - this.seen));
        this.seen = total;
        return this.left;
    }
}
