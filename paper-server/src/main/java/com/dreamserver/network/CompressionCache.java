package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/**
 * Compressed forms of big packets, found by their content (network.chunks.share), and of the smaller ones that go to many
 * players, like chat, scoreboards and the tab list (network.compress-once). The whole content is compared, not only
 * a checksum, so whatever a plugin or ViaVersion did to a packet, the result is exactly what compressing it would give.
 * Used by the network threads of all connections.
 */
public final class CompressionCache {

    /** Smaller packets have their own short memory: most are never seen again, so only the second one is kept. */
    private static final int MIN_SIZE = 4096;
    private static final int SMALL_SLOTS = 1024; // at most 8 MB
    private static final AtomicReferenceArray<Entry> SMALL = new AtomicReferenceArray<>(SMALL_SLOTS);
    private static final byte[] NONE = new byte[0];
    private static final LongAdder SMALL_HITS = new LongAdder(), SMALL_MISSES = new LongAdder();

    private static final class Entry {
        final long key;
        final byte[] raw;
        final byte[] compressed;

        Entry(final long key, final byte[] raw, final byte[] compressed) {
            this.key = key;
            this.raw = raw;
            this.compressed = compressed;
        }

        long size() {
            return this.raw.length + this.compressed.length;
        }
    }

    private static final ConcurrentHashMap<Long, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Entry> ORDER = new ConcurrentLinkedQueue<>(); // oldest first
    private static final AtomicLong BYTES = new AtomicLong();
    private static final LongAdder HITS = new LongAdder(), MISSES = new LongAdder();

    private CompressionCache() {
    }

    /** The key to ask and store with, or 0 when this packet is not worth it. The level of every connection is the same. */
    public static long key(final ByteBuf packet) {
        final int size = packet.readableBytes();
        if (size < MIN_SIZE ? !GlobalSettings.INSTANCE.networkCompressOnce : !ChunkPacketCache.useful) return 0;
        if (packet.nioBufferCount() != 1) return 0;
        final CRC32C checksum = new CRC32C();
        checksum.update(packet.nioBuffer());
        return (long) size << 32 | checksum.getValue();
    }

    /** Writes the compressed form and returns true when this exact content was compressed before. */
    public static boolean write(final long key, final ByteBuf packet, final ByteBuf out) {
        final boolean small = small(key);
        final Entry entry = small ? SMALL.get(slot(key)) : ENTRIES.get(key);
        if (entry == null || entry.key != key || !packet.nioBuffer().equals(ByteBuffer.wrap(entry.raw))) {
            (small ? SMALL_MISSES : MISSES).increment();
            return false;
        }
        (small ? SMALL_HITS : HITS).increment();
        out.writeBytes(entry.compressed);
        return true;
    }

    /** A copy of the content to call {@link #store} with, or null when it is not going to be kept. */
    public static byte @Nullable [] raw(final long key, final ByteBuf packet) {
        if (key == 0) return null;
        if (small(key)) {
            final Entry entry = SMALL.get(slot(key));
            if (entry == null || entry.key != key) { // seen for the first time
                SMALL.set(slot(key), new Entry(key, NONE, NONE));
                return null;
            }
        }
        return ByteBufUtil.getBytes(packet);
    }

    private static boolean small(final long key) {
        return key >>> 32 < MIN_SIZE;
    }

    private static int slot(final long key) {
        return (int) key & SMALL_SLOTS - 1;
    }

    /** Remembers the bytes just written to {@code out}, from {@code start} on. */
    public static void store(final long key, final byte @Nullable [] raw, final ByteBuf out, final int start) {
        if (raw == null) return;
        final byte[] compressed = new byte[out.writerIndex() - start];
        out.getBytes(start, compressed);
        final Entry entry = new Entry(key, raw, compressed);
        if (small(key)) {
            SMALL.set(slot(key), entry);
            return;
        }
        if (ENTRIES.putIfAbsent(key, entry) != null) return; // another thread was faster, or two contents with the same key
        ORDER.add(entry);
        BYTES.addAndGet(entry.size());
        final long limit = Math.max(8, GlobalSettings.INSTANCE.networkShareMb) * 1048576L;
        while (BYTES.get() > limit) {
            final Entry oldest = ORDER.poll();
            if (oldest == null) break;
            if (ENTRIES.remove(oldest.key, oldest)) BYTES.addAndGet(-oldest.size());
        }
    }

    static void clear() {
        for (Entry entry; (entry = ORDER.poll()) != null; ) if (ENTRIES.remove(entry.key, entry)) BYTES.addAndGet(-entry.size());
    }

    /** {used again, compressed, bytes kept}. */
    public static long[] stats() {
        return new long[] {HITS.sum(), MISSES.sum(), BYTES.get()};
    }

    /** {used again, compressed} of the smaller packets. */
    public static long[] smallStats() {
        return new long[] {SMALL_HITS.sum(), SMALL_MISSES.sum()};
    }
}
