package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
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
 * the codecs. The marker itself holds the blocks and nobody takes them out of it: a chunk can be read again while its
 * write still waits, and both get everything. Any write that does not go to a Lucid payload is "materialized" first
 * (codecs run on a copy without markers), and a marker without its blocks is an error, never an empty section.</p>
 */
public final class LucidChunks {

    public static final byte PAYLOAD_TYPE = 108; // 'l' in the .dreg payload type byte
    private static final String MARKER = "dream:lucid";
    private static final byte INNER_ZSTD = 1;
    private static final byte INNER_NONE = 0;

    /** Decoded containers waiting for the parser. */
    public record Section(PalettedContainer<BlockState> blocks, PalettedContainer<Holder<Biome>> biomes) {
    }

    /** The sections of a chunk that was read. The first parser gets the containers, any other gets its own. */
    private static final class Decoded {
        private final byte[] payload;
        private final @Nullable Section[] sections;

        private Decoded(final byte[] payload, final @Nullable Section[] sections) {
            this.payload = payload;
            this.sections = sections;
        }

        private synchronized Section take(final int index) throws IOException {
            Section section = this.sections[index];
            if (section == null) {
                final FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(body(this.payload)));
                section = java.util.Objects.requireNonNull(readSections(buf)[index]);
            }
            this.sections[index] = null;
            return section;
        }
    }

    private record DecodedSection(Decoded chunk, int index) {
    }

    static volatile @Nullable PalettedContainerFactory factory; // tests set it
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

    // ------------------------------------------------------------------ marker

    private static LongArrayTag marker(final Object blocks) {
        final LongArrayTag tag = new LongArrayTag(new long[0]);
        tag.dreamLucid = blocks;
        return tag;
    }

    /** The blocks of a marked section, only to be read; null when the section is not marked. */
    private static @Nullable Section view(final CompoundTag section) throws IOException {
        final Tag tag = section.get(MARKER);
        if (tag == null) return null;
        return switch (tag instanceof LongArrayTag marker ? marker.dreamLucid : null) {
            case LevelChunkSection s -> new Section(s.getStates(), (PalettedContainer<Holder<Biome>>) s.getBiomes());
            case Section s -> s;
            case DecodedSection s -> s.chunk().take(s.index());
            case null, default -> throw new IOException("Lucid section without its blocks; refusing to use an incomplete chunk");
        };
    }

    /** Saving: instead of encoding block states/biomes, mark the tag with the section. */
    public static boolean attach(final CompoundTag sectionTag, final LevelChunkSection section) {
        if (!enabled()) return false;
        sectionTag.put(MARKER, marker(section));
        return true;
    }

    /** Loading: containers for the parser to keep, or null for a normal NBT section. */
    public static @Nullable Section takeDecoded(final CompoundTag sectionTag) {
        try {
            final Section section = view(sectionTag);
            if (section == null || ((LongArrayTag) sectionTag.get(MARKER)).dreamLucid instanceof DecodedSection) return section;
            return new Section(section.blocks().copy(), section.biomes().copy()); // still being written
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** Any non-Lucid write: the chunk as complete NBT. The tag itself is not changed, others may be reading it. */
    public static CompoundTag materialize(final CompoundTag chunk) {
        final PalettedContainerFactory f = factory;
        if (f == null || !isMarked(chunk)) return chunk;
        final ListTag sections = chunk.getListOrEmpty("sections");
        final ListTag complete = new ListTag();
        for (int i = 0; i < sections.size(); i++) {
            Tag tag = sections.get(i);
            if (tag instanceof CompoundTag section && section.contains(MARKER)) {
                final Section blocks;
                try {
                    blocks = view(section);
                } catch (final IOException ex) {
                    throw new IllegalStateException(ex.getMessage(), ex);
                }
                final CompoundTag full = ChunkSaveFilter.shallow(section);
                full.remove(MARKER);
                full.store("block_states", f.blockStatesContainerCodec(), blocks.blocks());
                full.store("biomes", f.biomeContainerCodec(), blocks.biomes());
                tag = full;
            }
            complete.add(tag);
        }
        final CompoundTag out = ChunkSaveFilter.shallow(chunk);
        out.put("sections", complete);
        return out;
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
        final ListTag plain = new ListTag();
        for (int i = 0; i < sections.size(); i++) {
            Tag tag = sections.get(i);
            final Section s = tag instanceof CompoundTag section ? view(section) : null;
            if (s != null) {
                buf.writeByte(1);
                s.blocks().write(buf);
                s.biomes().write(buf);
                final CompoundTag unmarked = ChunkSaveFilter.shallow((CompoundTag) tag);
                unmarked.remove(MARKER);
                tag = unmarked;
            } else {
                buf.writeByte(0);
            }
            plain.add(tag);
        }
        final CompoundTag rest = ChunkSaveFilter.shallow(chunk); // others may be reading the chunk: it is not changed
        rest.put("sections", plain);
        final ByteArrayOutputStream skeleton = new ByteArrayOutputStream(8192);
        NbtIo.write(rest, new DataOutputStream(skeleton));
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

    static byte[] body(final byte[] payload) throws IOException {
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

    /** The same chunk compressed as zstd at another level, or null when it does not read back the same. */
    public static byte @Nullable [] recompress(final byte[] payload, final int level) throws IOException {
        final byte[] body = body(payload);
        final byte[] packed = ZstdRegionCodec.compressFrame(body, level);
        final byte[] out = new byte[packed.length + 2];
        out[0] = PAYLOAD_TYPE;
        out[1] = INNER_ZSTD;
        System.arraycopy(packed, 0, out, 2, packed.length);
        return java.util.Arrays.equals(body, body(out)) ? out : null;
    }

    private static @Nullable Section[] readSections(final FriendlyByteBuf buf) throws IOException {
        final PalettedContainerFactory f = factory;
        if (f == null) throw new IOException("Lucid chunk read before any world was loaded");
        final int version = buf.readInt();
        final int current = SharedConstants.getCurrentVersion().dataVersion().version();
        if (version != current) {
            throw new IOException("Lucid chunk written by data version " + version + " but this server is " + current
                + ". Convert the world to NBT (storage.chunk-format: nbt) with the old version before updating Minecraft.");
        }
        final Section[] decoded = new Section[buf.readVarInt()];
        for (int i = 0; i < decoded.length; i++) {
            if (buf.readByte() == 1) {
                final PalettedContainer<BlockState> blocks = f.createForBlockStates();
                blocks.read(buf);
                final PalettedContainer<Holder<Biome>> biomes = f.createForBiomes();
                biomes.read(buf);
                decoded[i] = new Section(blocks, biomes);
            }
        }
        return decoded;
    }

    /** Data version a Lucid payload was written with. */
    public static int dataVersion(final byte[] payload) throws IOException {
        final byte[] body = body(payload);
        return ((body[0] & 0xFF) << 24) | ((body[1] & 0xFF) << 16) | ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
    }

    /** Decodes a payload into the skeleton tag; sections carry markers for the parser (or full NBT when materialize). */
    public static CompoundTag decode(final byte[] payload, final boolean materialize) throws IOException {
        final FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(body(payload)));
        final Section[] decoded = readSections(buf);
        final int count = decoded.length;
        final Decoded holder = new Decoded(payload, decoded);
        final byte[] skeleton = new byte[buf.readVarInt()];
        buf.readBytes(skeleton);
        final CompoundTag chunk = ca.spottedleaf.moonrise.patches.nbt_rw.FastNBTParser.nbtIoReadStream(new ByteArrayInputStream(skeleton), NbtAccounter.unlimitedHeap());
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < Math.min(count, sections.size()); i++) {
            if (decoded[i] == null || !(sections.get(i) instanceof CompoundTag section)) continue;
            section.put(MARKER, marker(new DecodedSection(holder, i)));
        }
        return materialize ? materialize(chunk) : chunk;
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
            section.put(MARKER, marker(new Section(blocks, biomes)));
        }
        return encode(chunk);
    }
}
