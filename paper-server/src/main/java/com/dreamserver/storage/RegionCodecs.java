package com.dreamserver.storage;

import com.velocitypowered.natives.compression.VelocityCompressor;
import com.velocitypowered.natives.util.Natives;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import net.jpountz.lz4.LZ4BlockInputStream;
import org.jspecify.annotations.Nullable;

/**
 * Region chunk codecs. Deflate output is the standard zlib format used by vanilla (region compression id 2),
 * so worlds stay readable by any tool; only the implementation is faster:
 * zlib contexts are reused per thread instead of created per chunk, and compression uses libdeflate when the
 * Velocity natives have a binary for this platform (Linux x64/arm64, macOS arm64).
 */
public final class RegionCodecs {

    private static final ThreadLocal<Deflater[]> DEFLATERS = ThreadLocal.withInitial(() -> new Deflater[10]);
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);
    private static final ThreadLocal<VelocityCompressor[]> NATIVE = ThreadLocal.withInitial(() -> new VelocityCompressor[10]);
    private static volatile @Nullable Boolean nativeAvailable;

    private RegionCodecs() {
    }

    // ------------------------------------------------------------------ deflate (zlib)

    public static byte[] deflateJava(final byte[] raw, final int level) {
        final Deflater[] cache = DEFLATERS.get();
        Deflater deflater = cache[level];
        if (deflater == null) {
            deflater = cache[level] = new Deflater(level);
        } else {
            deflater.reset();
        }
        deflater.setInput(raw);
        deflater.finish();
        byte[] out = new byte[Math.max(64, raw.length / 3)];
        int length = 0;
        while (!deflater.finished()) {
            if (length == out.length) out = Arrays.copyOf(out, out.length * 2);
            length += deflater.deflate(out, length, out.length - length);
        }
        return length == out.length ? out : Arrays.copyOf(out, length);
    }

    public static byte[] inflateJava(final byte[] data, final int sizeHint) throws DataFormatException {
        final Inflater inflater = INFLATER.get();
        inflater.reset();
        inflater.setInput(data);
        byte[] out = new byte[sizeHint > 0 ? sizeHint : Math.max(1024, data.length * 6)];
        int length = 0;
        while (!inflater.finished()) {
            if (length == out.length) out = Arrays.copyOf(out, out.length * 2);
            final int n = inflater.inflate(out, length, out.length - length);
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                throw new DataFormatException("truncated zlib stream");
            }
            length += n;
        }
        return length == out.length ? out : Arrays.copyOf(out, length);
    }

    public static boolean nativeDeflateAvailable() {
        Boolean available = nativeAvailable;
        if (available == null) {
            try {
                available = !Natives.compress.getLoadedVariant().toLowerCase(java.util.Locale.ROOT).contains("java");
            } catch (final Throwable ex) {
                available = false;
            }
            nativeAvailable = available;
        }
        return available;
    }

    public static String nativeDeflateVariant() {
        try {
            return Natives.compress.getLoadedVariant();
        } catch (final Throwable ex) {
            return "unavailable";
        }
    }

    /** zlib output, via libdeflate when available, otherwise the reused Java deflater. */
    public static byte[] deflateNative(final byte[] raw, final int level) throws DataFormatException {
        if (!nativeDeflateAvailable()) {
            return deflateJava(raw, level);
        }
        final VelocityCompressor[] cache = NATIVE.get();
        VelocityCompressor compressor = cache[level];
        if (compressor == null) {
            compressor = cache[level] = Natives.compress.get().create(level);
        }
        final ByteBuf source = Unpooled.directBuffer(raw.length);
        final ByteBuf destination = Unpooled.directBuffer(raw.length + (raw.length >> 6) + 1024);
        try {
            source.writeBytes(raw);
            compressor.deflate(source, destination);
            final byte[] out = new byte[destination.readableBytes()];
            destination.readBytes(out);
            return out;
        } finally {
            source.release();
            destination.release();
        }
    }

    // ------------------------------------------------------------------ region stream wrappers (id 2)

    /** Output wrapper for region deflate: buffers the chunk and compresses it once on close. */
    public static java.io.OutputStream deflateOutput(final java.io.OutputStream out) {
        return new ZstdRegionCodec.BufferedCodecOutput(out) {
            @Override
            protected void encode(final byte[] raw, final java.io.OutputStream target) throws IOException {
                final int level = Math.max(1, Math.min(9, com.dreamserver.template.GlobalSettings.INSTANCE.deflateLevel));
                try {
                    target.write(deflateNative(raw, level));
                } catch (final DataFormatException ex) {
                    throw new IOException(ex);
                }
            }
        };
    }

    /** Input wrapper for region deflate: inflates the whole chunk with a reused inflater. */
    public static InputStream deflateInput(final InputStream in) throws IOException {
        try (in) {
            return new ByteArrayInputStream(inflateJava(in.readAllBytes(), 0));
        } catch (final DataFormatException ex) {
            throw new IOException(ex);
        }
    }

    // ------------------------------------------------------------------ any vanilla type

    /** Uncompressed NBT bytes of a chunk stored with the given region compression id, or null if unsupported. */
    public static byte @Nullable [] decompressAny(final int type, final byte[] data) {
        try {
            return switch (type) {
                case 1 -> readAll(new GZIPInputStream(new ByteArrayInputStream(data)));
                case 2 -> inflateJava(data, 0);
                case 3 -> data;
                case 4 -> readAll(new LZ4BlockInputStream(new ByteArrayInputStream(data)));
                case 127 -> ZstdRegionCodec.decodeCustom(data);
                default -> null;
            };
        } catch (final Exception ex) {
            return null;
        }
    }

    private static byte[] readAll(final InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }
}
