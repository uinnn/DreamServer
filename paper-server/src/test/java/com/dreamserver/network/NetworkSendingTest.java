package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import com.velocitypowered.natives.util.Natives;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class NetworkSendingTest {

    @AfterEach
    void reset() {
        GlobalSettings.INSTANCE.networkJoinPackets = false;
        GlobalSettings.INSTANCE.networkCompressOnce = false;
        AddressLimits.clear();
    }

    private static byte[] bytes(final Random random, final int size) {
        final byte[] bytes = new byte[size];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte[] sent(final List<byte[]> packets, final boolean join, final int flushEvery, final boolean encrypt) throws Exception {
        GlobalSettings.INSTANCE.networkJoinPackets = join;
        final EmbeddedChannel channel = new EmbeddedChannel(new Varint21LengthFieldPrepender());
        if (encrypt) channel.pipeline().addFirst(new CipherEncoder(Natives.cipher.get().forEncryption(new SecretKeySpec(new byte[16], "AES"), new byte[16])));
        final List<ChannelFuture> futures = new ArrayList<>();
        final List<ByteBuf> sources = new ArrayList<>();
        for (int i = 0; i < packets.size(); i++) {
            final ByteBuf source = Unpooled.copiedBuffer(packets.get(i));
            sources.add(source);
            if (i % 3 == 0) futures.add(channel.write(source));
            else channel.write(source, channel.voidPromise());
            if (i % flushEvery == 0) channel.flush();
        }
        channel.flush();
        final ByteBuf all = Unpooled.buffer();
        for (ByteBuf out; (out = channel.readOutbound()) != null; out.release()) all.writeBytes(out);
        for (final ChannelFuture future : futures) assertTrue(future.isSuccess());
        for (final ByteBuf source : sources) assertEquals(0, source.refCnt(), "not released");
        channel.finishAndReleaseAll();
        return ByteBufUtil.getBytes(all);
    }

    @Test
    void joinedPacketsAreTheSameBytes() throws Exception {
        final Random random = new Random(7);
        final List<byte[]> packets = new ArrayList<>();
        for (int i = 0; i < 3000; i++) packets.add(bytes(random, i % 97 == 0 ? 8000 + random.nextInt(40000) : 1 + random.nextInt(300)));
        for (final int flushEvery : new int[] {1, 10, 5000}) {
            assertArrayEquals(sent(packets, false, flushEvery, false), sent(packets, true, flushEvery, false));
            assertArrayEquals(sent(packets, false, flushEvery, true), sent(packets, true, flushEvery, true));
        }
    }

    @Test
    void closingFailsWhatWasNotSent() {
        GlobalSettings.INSTANCE.networkJoinPackets = true;
        final EmbeddedChannel channel = new EmbeddedChannel(new Varint21LengthFieldPrepender());
        final ChannelFuture future = channel.write(Unpooled.copiedBuffer(new byte[20]));
        assertFalse(future.isDone());
        channel.close();
        assertTrue(future.isDone());
        assertFalse(future.isSuccess());
    }

    @Test
    void smallPacketsAreKeptFromTheSecondTime() {
        GlobalSettings.INSTANCE.networkCompressOnce = true;
        final ByteBuf packet = Unpooled.wrappedBuffer(bytes(new Random(1), 700)), other = Unpooled.wrappedBuffer(bytes(new Random(2), 700));
        final ByteBuf out = Unpooled.buffer().writeByte(9).writeBytes(new byte[] {1, 2, 3});
        final long key = CompressionCache.key(packet);
        assertNotEquals(0, key);
        assertFalse(CompressionCache.write(key, packet, out));
        assertNull(CompressionCache.raw(key, packet), "once is not worth a copy");
        assertFalse(CompressionCache.write(key, packet, out));
        CompressionCache.store(key, CompressionCache.raw(key, packet), out, 1);
        final ByteBuf again = Unpooled.buffer();
        assertTrue(CompressionCache.write(key, packet, again));
        assertArrayEquals(new byte[] {1, 2, 3}, ByteBufUtil.getBytes(again));
        assertFalse(CompressionCache.write(key, other, again), "same key, other content");
    }

    @Test
    void limitsPerAddress() throws Exception {
        final Object key = AddressLimits.key(InetAddress.getByName("203.0.113.5"));
        final long second = 1_000_000_000L;
        assertTrue(AddressLimits.open(key, 2, 3, 0));
        assertTrue(AddressLimits.open(key, 2, 3, second));
        assertFalse(AddressLimits.open(key, 2, 3, 2 * second), "two are open");
        AddressLimits.closed(key);
        assertTrue(AddressLimits.open(key, 2, 3, 3 * second));
        AddressLimits.closed(key);
        assertFalse(AddressLimits.open(key, 2, 3, 4 * second), "three in this minute");
        assertTrue(AddressLimits.open(key, 2, 3, 61 * second), "a new minute");
        assertEquals(AddressLimits.key(InetAddress.getByName("2001:db8:1:2::1")), AddressLimits.key(InetAddress.getByName("2001:db8:1:2:ffff::9")));
        assertNotEquals(AddressLimits.key(InetAddress.getByName("2001:db8:1:2::1")), AddressLimits.key(InetAddress.getByName("2001:db8:1:3::1")));
    }
}
