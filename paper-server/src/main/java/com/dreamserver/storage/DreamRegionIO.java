package com.dreamserver.storage;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import ca.spottedleaf.moonrise.patches.nbt_rw.FastNBTParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.jspecify.annotations.Nullable;

/** Stream plumbing between {@code RegionFile} (Paper/Moonrise API) and {@link DreamRegionContainer}. */
public final class DreamRegionIO {

    private DreamRegionIO() {
    }

    public static int index(final ChunkPos pos) {
        return (pos.x() & 31) | ((pos.z() & 31) << 5);
    }

    public static @Nullable DataInputStream read(final DreamRegionContainer container, final ChunkPos pos) throws IOException {
        final byte[] payload = container.read(index(pos));
        if (payload == null || payload.length < 1) {
            return null;
        }
        if (payload[0] == LucidChunks.PAYLOAD_TYPE) {
            return new LucidSource(payload);
        }
        final RegionFileVersion version = RegionFileVersion.fromId(payload[0] & 0x7F);
        if (version == null) {
            throw new IOException("Chunk " + pos + " uses unknown compression " + (payload[0] & 0xFF));
        }
        return new DataInputStream(version.wrap(new ByteArrayInputStream(payload, 1, payload.length - 1)));
    }

    /** The chunk of a stream given by {@link #read}. Lucid chunks skip the bytes. */
    public static CompoundTag readTag(final DataInputStream in) throws IOException {
        return in instanceof LucidSource lucid ? LucidChunks.decode(lucid.payload, false) : FastNBTParser.nbtIoRead(in);
    }

    /** A Lucid chunk. Whoever reads the bytes, and not {@link #readTag}, gets complete NBT. */
    public static final class LucidSource extends DataInputStream {
        private final byte[] payload;

        private LucidSource(final byte[] payload) {
            super(new java.io.InputStream() {
                private @Nullable ByteArrayInputStream nbt;

                private ByteArrayInputStream nbt() throws IOException {
                    if (this.nbt == null) {
                        final ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
                        net.minecraft.nbt.NbtIo.write(LucidChunks.decode(payload, true), new DataOutputStream(out));
                        this.nbt = new ByteArrayInputStream(out.toByteArray());
                    }
                    return this.nbt;
                }

                @Override
                public int read() throws IOException {
                    return this.nbt().read();
                }

                @Override
                public int read(final byte[] to, final int offset, final int length) throws IOException {
                    return this.nbt().read(to, offset, length);
                }

                @Override
                public long skip(final long bytes) throws IOException {
                    return this.nbt().skip(bytes);
                }

                @Override
                public int available() throws IOException {
                    return this.nbt().available();
                }
            });
            this.payload = payload;
        }
    }

    /** Output for one chunk: on close, the compression byte + compressed data are appended to the container. */
    public static DataOutputStream output(final DreamRegionContainer container, final ChunkPos pos, final RegionFileVersion version) throws IOException {
        final PayloadBuffer buffer = new PayloadBuffer(version.getId(), () -> null);
        buffer.onClose = payload -> container.write(index(pos), payload);
        return new DataOutputStream(version.wrap(buffer));
    }

    /** Moonrise's two-step write: serialize now, append to the file when the IO thread runs the write task. */
    public static MoonriseRegionFileIO.RegionDataController.WriteData startWrite(
        final DreamRegionContainer container, final CompoundTag data, final ChunkPos pos, final RegionFileVersion version
    ) throws IOException {
        if (LucidChunks.isMarked(data)) {
            final byte[] lucid = LucidChunks.encode(ChunkSaveFilter.strip(data));
            return new MoonriseRegionFileIO.RegionDataController.WriteData(
                data, MoonriseRegionFileIO.RegionDataController.WriteData.WriteResult.WRITE, new LucidSink(),
                regionFile -> container.write(index(pos), lucid)
            );
        }
        final PayloadBuffer buffer = new PayloadBuffer(version.getId(), () -> null);
        final DataOutputStream out = new DataOutputStream(version.wrap(buffer));
        return new MoonriseRegionFileIO.RegionDataController.WriteData(
            data, MoonriseRegionFileIO.RegionDataController.WriteData.WriteResult.WRITE, out,
            regionFile -> container.write(index(pos), buffer.payload())
        );
    }

    /** Output given to the caller when the Lucid payload is already built: everything written to it is discarded. */
    public static final class LucidSink extends DataOutputStream {
        public LucidSink() {
            super(java.io.OutputStream.nullOutputStream());
        }
    }

    private interface PayloadSink {
        void accept(byte[] payload) throws IOException;
    }

    /** Collects compressed bytes, prefixed with the compression id byte. */
    private static final class PayloadBuffer extends ByteArrayOutputStream {
        private @Nullable PayloadSink onClose;
        private boolean closed;

        PayloadBuffer(final int compressionId, final java.util.function.Supplier<Object> unused) {
            super(8192);
            this.write(compressionId);
        }

        byte[] payload() {
            return this.toByteArray();
        }

        @Override
        public void close() throws IOException {
            if (this.closed) return;
            this.closed = true;
            if (this.onClose != null) this.onClose.accept(this.toByteArray());
        }
    }
}
