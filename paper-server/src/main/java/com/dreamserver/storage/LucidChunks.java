package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.jspecify.annotations.Nullable;

/**
 * Lucid chunk format (storage.chunk-format: lucid, needs storage.container: dream).
 *
 * <p>Sections are stored in the binary layout the server already uses for chunk packets (bits, palette as registry ids,
 * raw long array) instead of NBT decoded by DataFixerUpper codecs. Everything else stays NBT ("skeleton").</p>
 *
 * <p>The NBT pipeline is kept: when saving, {@code SerializableChunkData.write()} puts a marker in each section instead
 * of encoding it, and the .dreg writer turns marked chunks into a Lucid payload. When loading, the .dreg reader decodes
 * the sections and hands the parser a skeleton with markers; the parser takes the decoded containers instead of running
 * the codecs. Any write that does not go to a Lucid payload is "materialized" first (codecs run, markers removed), so
 * no path can ever store a chunk without its blocks.</p>
 */
public final class LucidChunks {

    public static final byte PAYLOAD_TYPE = 108; // 'l' in the .dreg payload type byte
    private static final String MARKER = "dream:lucid";
    private static final byte INNER_ZSTD = 1;
    private static final byte INNER_NONE = 0;
    private static final long EXPIRE_NANOS = 120_000_000_000L;

    private record Pending(Object value, long created) {
    }

    /** Decoded containers waiting for the parser. */
    public record Section(PalettedContainer<BlockState> blocks, PalettedContainer<Holder<Biome>> biomes) {
    }

    private static final Map<Long, Pending> PENDING = new ConcurrentHashMap<>();
    private static final AtomicLong IDS = new AtomicLong();
    private static volatile @Nullable PalettedContainerFactory factory;
    private static volatile boolean antiXray;

    private LucidChunks() {
    }

    public static boolean enabled() {
        return GlobalSettings.INSTANCE.chunkFormat.trim().equalsIgnoreCase("lucid") && DreamRegionStorage.enabled() && !antiXray && factory != null;
    }

    /** Called when a world is created (registries are ready). */
    public static void onWorldLoad(final ServerLevel level) {
        factory = level.palettedContainerFactory();
        if (level.paperConfig().anticheat.antiXray.enabled) {
            antiXray = true;
        }
    }

    // ------------------------------------------------------------------ side channel

    private static long park(final Object value) {
        final long now = System.nanoTime();
        if (PENDING.size() > 4096) {
            for (final Iterator<Pending> it = PENDING.values().iterator(); it.hasNext();) {
                if (now - it.next().created() > EXPIRE_NANOS) it.remove();
            }
        }
        final long id = IDS.incrementAndGet();
        PENDING.put(id, new Pending(value, now));
        return id;
    }

    private static @Nullable Object take(final CompoundTag section) {
        final long id = section.getLongOr(MARKER, 0L);
        if (id == 0L) return null;
        section.remove(MARKER);
        final Pending pending = PENDING.remove(id);
        return pending == null ? null : pending.value();
    }

    /** Saving: instead of encoding block states/biomes, park the section and mark the tag. */
    public static boolean attach(final CompoundTag sectionTag, final LevelChunkSection section) {
        if (!enabled()) return false;
        sectionTag.putLong(MARKER, park(section));
        return true;
    }

    /** Loading: the containers decoded by the .dreg reader, or null for a normal NBT section. */
    public static @Nullable Section takeDecoded(final CompoundTag sectionTag) {
        return take(sectionTag) instanceof Section s ? s : null;
    }

    /** Any non-Lucid write: run the codecs for marked sections so the NBT is complete. Returns the tag itself. */
    public static CompoundTag materialize(final CompoundTag chunk) {
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            if (!(sections.get(i) instanceof CompoundTag section) || !section.contains(MARKER)) continue;
            final Object value = take(section);
            final PalettedContainerFactory f = factory;
            if (value instanceof LevelChunkSection levelSection && f != null) {
                section.store("block_states", f.blockStatesContainerCodec(), levelSection.getStates());
                section.store("biomes", f.biomeContainerCodec(), levelSection.getBiomes());
            } else if (value instanceof Section decoded && f != null) {
                section.store("block_states", f.blockStatesContainerCodec(), decoded.blocks());
                section.store("biomes", f.biomeContainerCodec(), decoded.biomes());
            } else {
                throw new IllegalStateException("Lucid section data expired before it was written; refusing to write an incomplete chunk");
            }
        }
        return chunk;
    }

    public static boolean isMarked(final CompoundTag chunk) {
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            if (sections.get(i) instanceof CompoundTag s && s.contains(MARKER)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ payload

    /** .dreg payload for a marked chunk: type byte, inner compression byte, compressed body. */
    public static byte[] encode(final CompoundTag chunk) throws IOException {
        final ByteBuf raw = Unpooled.buffer(32768);
        final FriendlyByteBuf buf = new FriendlyByteBuf(raw);
        buf.writeInt(SharedConstants.getCurrentVersion().dataVersion().version());
        final ListTag sections = chunk.getListOrEmpty("sections");
        buf.writeVarInt(sections.size());
        for (int i = 0; i < sections.size(); i++) {
            final Object value = sections.get(i) instanceof CompoundTag section ? take(section) : null;
            if (value instanceof LevelChunkSection s) {
                buf.writeByte(1);
                s.getStates().write(buf);
                s.getBiomes().write(buf);
            } else if (value instanceof Section s) {
                buf.writeByte(1);
                s.blocks().write(buf);
                s.biomes().write(buf);
            } else {
                buf.writeByte(0);
            }
        }
        final ByteArrayOutputStream skeleton = new ByteArrayOutputStream(8192);
        NbtIo.write(chunk, new DataOutputStream(skeleton)); // markers were removed by take()
        buf.writeVarInt(skeleton.size());
        buf.writeBytes(skeleton.toByteArray());
        final byte[] body = new byte[raw.readableBytes()];
        raw.readBytes(body);
        final boolean zstd = net.minecraft.world.level.chunk.storage.RegionFileVersion.getSelected() == net.minecraft.world.level.chunk.storage.RegionFileVersion.VERSION_ZSTD;
        final byte[] packed;
        try {
            packed = zstd ? ZstdRegionCodec.compressFrame(body) : RegionCodecs.deflateNative(body, Math.max(1, Math.min(9, GlobalSettings.INSTANCE.deflateLevel)));
        } catch (final java.util.zip.DataFormatException ex) {
            throw new IOException(ex);
        }
        final byte[] payload = new byte[packed.length + 2];
        payload[0] = PAYLOAD_TYPE;
        payload[1] = zstd ? INNER_ZSTD : 2;
        System.arraycopy(packed, 0, payload, 2, packed.length);
        return payload;
    }

    private static byte[] body(final byte[] payload) throws IOException {
        final byte[] packed = java.util.Arrays.copyOfRange(payload, 2, payload.length);
        try {
            return switch (payload[1]) {
                case INNER_ZSTD -> ZstdRegionCodec.decompressFrame(packed);
                case 2 -> RegionCodecs.inflateJava(packed, 0);
                case INNER_NONE -> packed;
                default -> throw new IOException("Unknown Lucid inner compression " + payload[1]);
            };
        } catch (final java.util.zip.DataFormatException ex) {
            throw new IOException(ex);
        }
    }

    /** Data version a Lucid payload was written with. */
    public static int dataVersion(final byte[] payload) throws IOException {
        final byte[] body = body(payload);
        return ((body[0] & 0xFF) << 24) | ((body[1] & 0xFF) << 16) | ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
    }

    /** Decodes a payload into the skeleton tag; sections carry markers for the parser (or full NBT when materialize). */
    public static CompoundTag decode(final byte[] payload, final boolean materialize) throws IOException {
        final PalettedContainerFactory f = factory;
        if (f == null) throw new IOException("Lucid chunk read before any world was loaded");
        final FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(body(payload)));
        final int version = buf.readInt();
        final int current = SharedConstants.getCurrentVersion().dataVersion().version();
        if (version != current) {
            throw new IOException("Lucid chunk written by data version " + version + " but this server is " + current
                + ". Convert the world to NBT (storage.chunk-format: nbt) with the old version before updating Minecraft.");
        }
        final int count = buf.readVarInt();
        final Section[] decoded = new Section[count];
        for (int i = 0; i < count; i++) {
            if (buf.readByte() == 1) {
                final PalettedContainer<BlockState> blocks = f.createForBlockStates();
                blocks.read(buf);
                final PalettedContainer<Holder<Biome>> biomes = f.createForBiomes();
                biomes.read(buf);
                decoded[i] = new Section(blocks, biomes);
            }
        }
        final byte[] skeleton = new byte[buf.readVarInt()];
        buf.readBytes(skeleton);
        final CompoundTag chunk = NbtIo.read(new DataInputStream(new ByteArrayInputStream(skeleton)), NbtAccounter.unlimitedHeap());
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < Math.min(count, sections.size()); i++) {
            if (decoded[i] == null || !(sections.get(i) instanceof CompoundTag section)) continue;
            if (materialize) {
                section.store("block_states", f.blockStatesContainerCodec(), decoded[i].blocks());
                section.store("biomes", f.biomeContainerCodec(), decoded[i].biomes());
            } else {
                section.putLong(MARKER, park(decoded[i]));
            }
        }
        return chunk;
    }

    /** Payload -> complete NBT chunk payload in the selected compression (used when converting back). */
    public static byte[] toNbtPayload(final byte[] payload) throws IOException {
        final CompoundTag chunk = decode(payload, true);
        final ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
        final net.minecraft.world.level.chunk.storage.RegionFileVersion version = net.minecraft.world.level.chunk.storage.RegionFileVersion.getSelected();
        out.write(version.getId());
        try (DataOutputStream data = new DataOutputStream(version.wrap(out))) {
            NbtIo.write(chunk, data);
        }
        return out.toByteArray();
    }

    /** NBT payload (any compression) -> Lucid payload. */
    public static byte @Nullable [] fromNbtPayload(final byte[] payload, final java.util.function.UnaryOperator<CompoundTag> upgrade) throws IOException {
        final PalettedContainerFactory f = factory;
        final byte[] raw = RegionCodecs.decompressAny(payload[0] & 0x7F, java.util.Arrays.copyOfRange(payload, 1, payload.length));
        if (raw == null || f == null) return null;
        final CompoundTag chunk = upgrade.apply(NbtIo.read(new DataInputStream(new ByteArrayInputStream(raw)), NbtAccounter.unlimitedHeap())); // DataFixer, as on a normal load
        if (chunk.getIntOr("DataVersion", -1) != SharedConstants.getCurrentVersion().dataVersion().version()) return null;
        if (!chunk.getStringOr("status", chunk.getStringOr("Status", "")).endsWith("full")) return null;
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            if (!(sections.get(i) instanceof CompoundTag section) || !section.contains("block_states")) continue;
            final PalettedContainer<BlockState> blocks = f.blockStatesContainerCodec().parse(NbtOps.INSTANCE, section.get("block_states")).getOrThrow();
            final PalettedContainer<Holder<Biome>> biomes = section.contains("biomes")
                ? f.biomeContainerRWCodec().parse(NbtOps.INSTANCE, section.get("biomes")).getOrThrow() : f.createForBiomes();
            section.remove("block_states");
            section.remove("biomes");
            section.putLong(MARKER, park(new Section(blocks, biomes)));
        }
        return encode(chunk);
    }
}
