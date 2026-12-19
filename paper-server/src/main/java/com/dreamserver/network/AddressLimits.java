package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import io.netty.channel.Channel;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Connections one address may have open and open per minute (network.per-address.*), checked before anything is set up for the
 * connection, so it also covers pings of the server list and clients that never log in. This machine is never limited, and
 * nothing is when a proxy forwards the players: then all of them come from the address of the proxy.
 */
public final class AddressLimits {

    private static final long MINUTE = 60_000_000_000L;
    private static final ConcurrentHashMap<Object, Use> USES = new ConcurrentHashMap<>();
    private static final LongAdder REFUSED = new LongAdder();
    private static volatile long lastClean = System.nanoTime();

    /** {@code minute} is when the running minute began. Never changed, always replaced. */
    record Use(int open, int opened, long minute) {
        Use opened(final long now) {
            return now - this.minute >= MINUTE ? new Use(this.open + 1, 1, now) : new Use(this.open + 1, this.opened + 1, this.minute);
        }
    }

    private AddressLimits() {
    }

    /** Any network thread: whether the new connection may stay. One that may is counted until it closes. */
    public static boolean accept(final Channel channel) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (s.networkAddressOpen <= 0 && s.networkAddressPerMinute <= 0) return true;
        if (!(channel.remoteAddress() instanceof final InetSocketAddress remote) || remote.getAddress() == null || remote.getAddress().isLoopbackAddress() || proxied()) return true;
        final Object key = key(remote.getAddress());
        final long now = System.nanoTime();
        clean(now);
        if (!open(key, s.networkAddressOpen, s.networkAddressPerMinute, now)) {
            REFUSED.increment();
            return false;
        }
        channel.closeFuture().addListener(future -> closed(key));
        return true;
    }

    private static boolean proxied() {
        final GlobalConfiguration.Proxies proxies = GlobalConfiguration.get().proxies;
        return proxies.proxyProtocol || proxies.velocity.enabled || org.spigotmc.SpigotConfig.bungee;
    }

    /** One home has a whole /64 of IPv6 addresses. */
    static Object key(final InetAddress address) {
        return address instanceof Inet6Address ? java.nio.ByteBuffer.wrap(Arrays.copyOf(address.getAddress(), 8)) : address;
    }

    static boolean open(final Object key, final int maxOpen, final int perMinute, final long now) {
        final boolean[] accepted = {false};
        USES.compute(key, (k, old) -> {
            final Use use = old == null ? new Use(0, 0, now) : old;
            final Use next = use.opened(now);
            accepted[0] = (maxOpen <= 0 || next.open <= maxOpen) && (perMinute <= 0 || next.opened <= perMinute);
            return accepted[0] ? next : use;
        });
        return accepted[0];
    }

    static void closed(final Object key) {
        USES.computeIfPresent(key, (k, use) -> new Use(Math.max(0, use.open - 1), use.opened, use.minute));
    }

    private static void clean(final long now) {
        if (now - lastClean < MINUTE) return;
        lastClean = now;
        USES.values().removeIf(use -> use.open == 0 && now - use.minute >= MINUTE);
    }

    static void clear() {
        USES.clear();
    }

    public static long refused() {
        return REFUSED.sum();
    }
}
