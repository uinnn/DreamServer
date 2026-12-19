package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdDictCompress;
import com.github.luben.zstd.ZstdDictDecompress;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Region chunk codec stored under vanilla's custom compression id (127): the chunk payload starts with the
 * UTF name {@code dreamserver:zstd}, followed by one zstd frame that records its content size and dictionary id.
 */
public final class ZstdRegionCodec {

    public static final String NAME = "dreamserver:zstd";

    private record CompressKey(int level, long dictId) {
    }

    private static final ThreadLocal<Map<CompressKey, ZstdCompressCtx>> COMPRESS = ThreadLocal.withInitial(HashMap::new);
    private static final ThreadLocal<Map<Long, ZstdDecompressCtx>> DECOMPRESS = ThreadLocal.withInitial(HashMap::new);
    private static final Map<CompressKey, ZstdDictCompress> DIGESTED = new java.util.concurrent.ConcurrentHashMap<>();

    private ZstdRegionCodec() {
    }

    /** One zstd frame for these bytes, with the active dictionary when there is one. */
    public static byte[] compressFrame(final byte[] raw) {
        return compressFrame(raw, GlobalSettings.INSTANCE.zstdLevel);
    }

    /** One zstd frame at an explicit level (the cold tier uses a high one). */
    public static byte[] compressFrame(final byte[] raw, final int requestedLevel) {
        final int level = Math.max(1, Math.min(22, requestedLevel));
        final long dictId = ZstdDictionaries.activeId();
        final CompressKey key = new CompressKey(level, dictId);
        ZstdCompressCtx ctx = COMPRESS.get().get(key);
        if (ctx == null) {
            ctx = new ZstdCompressCtx().setLevel(level).setContentSize(true).setChecksum(false).setDictID(true);
            if (dictId != 0) {
                final byte[] dict = ZstdDictionaries.raw(dictId);
                if (dict != null) {
                    ctx.loadDict(DIGESTED.computeIfAbsent(key, k -> new ZstdDictCompress(dict, k.level())));
                }
            }
            COMPRESS.get().put(key, ctx);
        }
        return ctx.compress(raw);
    }

    public static byte[] decompressFrame(final byte[] frame) throws IOException {
        final long size = Zstd.getFrameContentSize(frame);
        if (size < 0 || size > Integer.MAX_VALUE) {
            throw new IOException("zstd chunk without a valid content size");
        }
        final long dictId = Zstd.getDictIdFromFrame(frame);
        ZstdDecompressCtx ctx = DECOMPRESS.get().get(dictId);
        if (ctx == null) {
            ctx = new ZstdDecompressCtx();
            if (dictId != 0) {
                final ZstdDictDecompress dict = ZstdDictionaries.forDecompression(dictId);
                if (dict == null) {
                    throw new IOException("zstd dictionary " + Long.toUnsignedString(dictId) + " is missing (copy its .dict into zstd-dictionaries/)");
                }
                ctx.loadDict(dict);
            }
            DECOMPRESS.get().put(dictId, ctx);
        }
        return ctx.decompress(frame, (int) size);
    }

    /** Decodes a custom-compressed chunk payload (everything after the compression type byte). */
    public static byte[] decodeCustom(final byte[] payload) throws IOException {
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        final String name = in.readUTF();
        if (!NAME.equals(name)) {
            throw new IOException("Unrecognized custom compression " + name);
        }
        return decompressFrame(in.readAllBytes());
    }

    /** Input wrapper for region id 127: reads the codec name, then decodes. */
    public static InputStream customInput(final InputStream in) throws IOException {
        try (in) {
            final DataInputStream data = new DataInputStream(in);
            final String name = data.readUTF();
            if (!NAME.equals(name)) {
                throw new IOException("Unrecognized custom compression " + name);
            }
            return new ByteArrayInputStream(decompressFrame(data.readAllBytes()));
        }
    }

    /** Output wrapper: buffers the chunk, then writes the name and one frame when closed. */
    public static OutputStream output(final OutputStream out) {
        return new BufferedCodecOutput(out) {
            @Override
            protected void encode(final byte[] raw, final OutputStream target) throws IOException {
                final DataOutputStream data = new DataOutputStream(target);
                data.writeUTF(NAME);
                data.write(compressFrame(raw));
                data.flush();
            }
        };
    }

    /** Collects all writes, encodes them once on close. */
    public abstract static class BufferedCodecOutput extends FilterOutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(16384);
        private boolean closed;

        protected BufferedCodecOutput(final OutputStream out) {
            super(out);
        }

        @Override
        public void write(final int b) {
            this.buffer.write(b);
        }

        @Override
        public void write(final byte[] b, final int off, final int len) {
            this.buffer.write(b, off, len);
        }

        @Override
        public void flush() {
            // data is only written on close
        }

        @Override
        public void close() throws IOException {
            if (this.closed) {
                return;
            }
            this.closed = true;
            try {
                this.encode(this.buffer.toByteArray(), this.out);
            } finally {
                this.out.close();
            }
        }

        protected abstract void encode(byte[] raw, OutputStream target) throws IOException;
    }
}
