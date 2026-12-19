package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.VarInt;
import org.jspecify.annotations.Nullable;

/**
 * Puts the packets between two flushes in one buffer (network.join-packets), instead of one buffer for each: less memory to
 * ask for, one call to encrypt and one thing to write. The bytes are the same. One per connection, network thread only.
 */
public final class JoinedFrames {

    private static final int MAX_BUFFER = 1 << 16, MAX_PACKET = 1 << 13; // bigger packets keep their own buffer

    private @Nullable ByteBuf buffer;
    private @Nullable List<ChannelPromise> promises; // who wants to know when it was written
    private int expected = 512;

    /** Takes over the packet and its promise; false when it has to go the normal way. */
    public boolean add(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
        if (!(msg instanceof final ByteBuf packet) || !GlobalSettings.INSTANCE.networkJoinPackets || packet.readableBytes() > MAX_PACKET) {
            this.write(ctx); // keep the order
            return false;
        }
        try {
            final int length = packet.readableBytes(), size = VarInt.getByteSize(length) + length;
            if (this.buffer != null && this.buffer.readableBytes() + size > MAX_BUFFER) this.write(ctx);
            if (this.buffer == null) this.buffer = ctx.alloc().directBuffer(Math.max(this.expected, size));
            VarInt.write(this.buffer, length);
            this.buffer.writeBytes(packet, packet.readerIndex(), length);
            Bandwidth.count(ctx.channel(), size);
        } finally {
            packet.release();
        }
        if (!promise.isVoid()) {
            if (this.promises == null) this.promises = new ArrayList<>();
            this.promises.add(promise);
        }
        return true;
    }

    /** Hands over what was collected, before a flush or a packet that is not collected. */
    public void write(final ChannelHandlerContext ctx) {
        final ByteBuf ready = this.buffer;
        if (ready == null) return;
        final List<ChannelPromise> waiting = this.promises;
        this.buffer = null;
        this.promises = null;
        this.expected = Math.clamp(ready.readableBytes() + (ready.readableBytes() >> 2), 512, MAX_BUFFER);
        if (waiting == null) {
            ctx.write(ready, ctx.voidPromise());
            return;
        }
        ctx.write(ready).addListener((ChannelFutureListener) future -> {
            for (final ChannelPromise promise : waiting) {
                if (future.isSuccess()) promise.trySuccess();
                else promise.tryFailure(future.cause());
            }
        });
    }

    /** The connection is gone. */
    public void discard() {
        if (this.buffer != null) this.buffer.release();
        this.buffer = null;
        final List<ChannelPromise> waiting = this.promises;
        this.promises = null;
        if (waiting != null) for (final ChannelPromise promise : waiting) promise.tryFailure(new ClosedChannelException());
    }
}
