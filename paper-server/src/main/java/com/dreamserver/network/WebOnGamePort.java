package com.dreamserver.network;

import com.dreamserver.profiler.ProfilerWeb;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.ReferenceCountUtil;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * Lets a browser open the profiler viewer on the port of the game (profiler.web.game-port). The first bytes of a connection
 * tell who it is: a browser starts with "GET " or "POST ", which can never be the start of the game's handshake. The bytes of
 * a browser are passed on to the viewer, which then only listens inside this machine. Only the pages of the viewer are taken:
 * every other request goes on to the plugins that also serve HTTP on this port (resource packs, web editors). Players lose
 * this handler with their first packet. One per connection, network thread only.
 */
public final class WebOnGamePort extends ChannelInboundHandlerAdapter {

    private static final List<byte[]> STARTS = List.of("GET ".getBytes(StandardCharsets.US_ASCII), "POST ".getBytes(StandardCharsets.US_ASCII));
    private static final int MAX_OPEN = 64, IDLE_SECONDS = 60, MAX_LINE = 8192;
    private static final AtomicInteger OPEN = new AtomicInteger();

    /** Where the viewer listens; null while the option is off. */
    private static volatile @Nullable InetSocketAddress viewer;

    private @Nullable ByteBuf first; // until it is clear who this is, or the viewer is reached
    private boolean opening;

    private WebOnGamePort() {
    }

    public static void viewer(final @Nullable InetSocketAddress address) {
        viewer = address;
    }

    /** New connection of the game port, when all the handlers of the game are in place. */
    public static void add(final Channel channel) {
        if (viewer != null && !GlobalConfiguration.get().proxies.proxyProtocol) channel.pipeline().addFirst("dream-web", new WebOnGamePort());
    }

    /** TRUE for a browser, FALSE for the game, null when more bytes are needed. */
    static @Nullable Boolean browser(final ByteBuf bytes) {
        for (final byte[] start : STARTS) {
            final int length = Math.min(start.length, bytes.readableBytes());
            int same = 0;
            while (same < length && bytes.getByte(bytes.readerIndex() + same) == start[same]) same++;
            if (same == length) return length == start.length ? Boolean.TRUE : null;
        }
        return Boolean.FALSE;
    }

    /** The path a browser asks for, without the query; empty when there is none, null when more bytes are needed. */
    static @Nullable String path(final ByteBuf bytes) {
        final int from = bytes.readerIndex(), end = from + Math.min(bytes.readableBytes(), MAX_LINE);
        final int start = bytes.indexOf(from, end, (byte) ' ') + 1; // after "GET " or "POST "
        for (int i = start; i < end; i++) {
            final byte b = bytes.getByte(i);
            if (b == ' ' || b == '?' || b == '\r' || b == '\n') return bytes.toString(start, i - start, StandardCharsets.US_ASCII);
        }
        return end - from == MAX_LINE ? "" : null;
    }

    @Override
    public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
        if (!(msg instanceof final ByteBuf bytes)) {
            ctx.fireChannelRead(msg);
            return;
        }
        this.first = this.first == null ? bytes : Unpooled.wrappedBuffer(this.first, bytes);
        if (this.opening) return;
        final Boolean browser = browser(this.first);
        if (browser == null) return;
        final String path = browser ? path(this.first) : "";
        if (path == null) return;
        if (browser && ProfilerWeb.serves(path)) {
            this.open(ctx);
        } else {
            ctx.pipeline().remove(this); // handlerRemoved passes the bytes on
        }
    }

    @Override
    public void handlerRemoved(final ChannelHandlerContext ctx) {
        final ByteBuf bytes = this.first;
        this.first = null;
        if (bytes != null) ctx.fireChannelRead(bytes);
    }

    @Override
    public void channelInactive(final ChannelHandlerContext ctx) {
        if (this.first != null) this.first.release();
        this.first = null;
        ctx.fireChannelInactive();
    }

    private void open(final ChannelHandlerContext ctx) {
        this.opening = true;
        final Channel browser = ctx.channel();
        final InetSocketAddress target = viewer;
        if (target == null || OPEN.incrementAndGet() > MAX_OPEN) {
            if (target != null) OPEN.decrementAndGet();
            browser.close();
            return;
        }
        browser.closeFuture().addListener(future -> OPEN.decrementAndGet());
        browser.config().setAutoRead(false);
        for (final String name : browser.pipeline().names()) { // nothing of the game may see this connection
            if (browser.pipeline().get(name) != null && browser.pipeline().get(name) != this) browser.pipeline().remove(name);
        }
        new Bootstrap().group(browser.eventLoop()).channel(browser.getClass()).option(ChannelOption.AUTO_READ, false).handler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                channel.pipeline().addLast(new Relay(browser));
            }
        }).connect(target).addListener((ChannelFutureListener) connected -> {
            if (!connected.isSuccess() || !browser.isActive()) {
                connected.channel().close();
                browser.close();
                return;
            }
            final Channel web = connected.channel();
            browser.pipeline().addLast(new IdleStateHandler(0, 0, IDLE_SECONDS), new Relay(web));
            web.writeAndFlush(this.first);
            this.first = null;
            browser.pipeline().remove(this);
            web.read();
            browser.read();
        });
    }

    /** Passes bytes to the other side, and reads more only when they were taken. */
    private static final class Relay extends ChannelInboundHandlerAdapter {

        private final Channel other;

        Relay(final Channel other) {
            this.other = other;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
            if (!this.other.isActive()) {
                ReferenceCountUtil.release(msg);
                return;
            }
            this.other.writeAndFlush(msg).addListener(written -> {
                if (written.isSuccess()) ctx.channel().read();
                else ctx.close();
            });
        }

        @Override
        public void channelInactive(final ChannelHandlerContext ctx) {
            if (this.other.isActive()) this.other.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
        }

        @Override
        public void userEventTriggered(final ChannelHandlerContext ctx, final Object event) {
            if (event instanceof io.netty.handler.timeout.IdleStateEvent) ctx.close();
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            ctx.close();
        }
    }
}
