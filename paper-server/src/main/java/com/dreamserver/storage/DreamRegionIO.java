package com.dreamserver.storage;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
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
        final RegionFileVersion version = RegionFileVersion.fromId(payload[0] & 0x7F);
        if (version == null) {
            throw new IOException("Chunk " + pos + " uses unknown compression " + (payload[0] & 0xFF));
        }
        return new DataInputStream(version.wrap(new ByteArrayInputStream(payload, 1, payload.length - 1)));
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
        final PayloadBuffer buffer = new PayloadBuffer(version.getId(), () -> null);
        final DataOutputStream out = new DataOutputStream(version.wrap(buffer));
        return new MoonriseRegionFileIO.RegionDataController.WriteData(
            data, MoonriseRegionFileIO.RegionDataController.WriteData.WriteResult.WRITE, out,
            regionFile -> container.write(index(pos), buffer.payload())
        );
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
