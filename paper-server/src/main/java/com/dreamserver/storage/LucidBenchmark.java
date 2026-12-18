package com.dreamserver.storage;

import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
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
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

/**
 * Prototype of the Lucid chunk format: sections (block states, biomes, light) are stored in the binary layout the
 * server already uses for chunk packets (bits, palette as registry ids, raw long array) instead of NBT trees decoded
 * through DataFixerUpper codecs. The rest of the chunk stays NBT in both paths so only the section cost is compared.
 */
public final class LucidBenchmark {

    private LucidBenchmark() {
    }

    /** Decoded section data of one chunk. */
    private record Section(byte y, PalettedContainer<BlockState> blocks, PalettedContainer<Holder<Biome>> biomes, byte[] blockLight, byte[] skyLight) {
    }

    private record Chunk(CompoundTag rest, List<Section> sections) {
    }

    public record Result(String name, double encodeUs, double decodeUs, long rawBytes, long zstdBytes) {
    }

    public static List<Result> run(final ServerLevel level, final List<CompoundTag> tags) throws IOException {
        final PalettedContainerFactory factory = level.palettedContainerFactory();
        final Codec<PalettedContainer<BlockState>> blockCodec = factory.blockStatesContainerCodec();
        final Codec<PalettedContainer<Holder<Biome>>> biomeCodec = factory.biomeContainerRWCodec();

        // decode once through the game's own path to get real in-memory sections
        final List<Chunk> chunks = new ArrayList<>(tags.size());
        for (final CompoundTag tag : tags) chunks.add(decodeNbt(tag, blockCodec, biomeCodec, factory));

        long nbtEncode = Long.MAX_VALUE, nbtDecode = Long.MAX_VALUE, lucidEncode = Long.MAX_VALUE, lucidDecode = Long.MAX_VALUE;
        byte[][] nbt = new byte[chunks.size()][];
        byte[][] lucid = new byte[chunks.size()][];
        for (int round = 0; round < 4; round++) { // round 0 warms the JIT
            long t0 = System.nanoTime();
            for (int i = 0; i < chunks.size(); i++) nbt[i] = encodeNbt(chunks.get(i), blockCodec, biomeCodec);
            long t1 = System.nanoTime();
            for (int i = 0; i < chunks.size(); i++) {
                decodeNbt(NbtIo.read(new DataInputStream(new ByteArrayInputStream(nbt[i])), NbtAccounter.unlimitedHeap()), blockCodec, biomeCodec, factory);
            }
            long t2 = System.nanoTime();
            for (int i = 0; i < chunks.size(); i++) lucid[i] = encodeLucid(chunks.get(i));
            long t3 = System.nanoTime();
            for (int i = 0; i < chunks.size(); i++) decodeLucid(lucid[i], factory);
            long t4 = System.nanoTime();
            if (round > 0) {
                nbtEncode = Math.min(nbtEncode, t1 - t0);
                nbtDecode = Math.min(nbtDecode, t2 - t1);
                lucidEncode = Math.min(lucidEncode, t3 - t2);
                lucidDecode = Math.min(lucidDecode, t4 - t3);
            }
        }
        // correctness: Lucid must give back exactly the same chunk as the NBT path
        for (int i = 0; i < chunks.size(); i++) {
            final String problem = difference(chunks.get(i), decodeLucid(lucid[i], factory));
            if (problem != null) throw new IOException("Lucid round trip differs for chunk " + i + ": " + problem);
        }
        final int n = chunks.size();
        return List.of(
            new Result("NBT (current)", nbtEncode / 1000.0 / n, nbtDecode / 1000.0 / n, total(nbt), zstd(nbt)),
            new Result("Lucid", lucidEncode / 1000.0 / n, lucidDecode / 1000.0 / n, total(lucid), zstd(lucid)));
    }

    // ------------------------------------------------------------------ NBT path (what the game does today)

    private static Chunk decodeNbt(final CompoundTag tag, final Codec<PalettedContainer<BlockState>> blockCodec,
                                   final Codec<PalettedContainer<Holder<Biome>>> biomeCodec, final PalettedContainerFactory factory) {
        final CompoundTag rest = tag.copy();
        rest.remove("sections");
        final ListTag list = tag.getListOrEmpty("sections");
        final List<Section> sections = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            final CompoundTag s = list.getCompoundOrEmpty(i);
            final PalettedContainer<BlockState> blocks = s.getCompound("block_states")
                .map(t -> blockCodec.parse(NbtOps.INSTANCE, t).getOrThrow()).orElseGet(factory::createForBlockStates);
            final PalettedContainer<Holder<Biome>> biomes = s.getCompound("biomes")
                .map(t -> biomeCodec.parse(NbtOps.INSTANCE, t).getOrThrow()).orElseGet(factory::createForBiomes);
            sections.add(new Section(s.getByteOr("Y", (byte) 0), blocks, biomes,
                s.getByteArray("BlockLight").orElse(null), s.getByteArray("SkyLight").orElse(null)));
        }
        return new Chunk(rest, sections);
    }

    private static byte[] encodeNbt(final Chunk chunk, final Codec<PalettedContainer<BlockState>> blockCodec,
                                    final Codec<PalettedContainer<Holder<Biome>>> biomeCodec) throws IOException {
        final CompoundTag tag = chunk.rest().copy();
        final ListTag list = new ListTag();
        for (final Section s : chunk.sections()) {
            final CompoundTag section = new CompoundTag();
            section.putByte("Y", s.y());
            section.put("block_states", blockCodec.encodeStart(NbtOps.INSTANCE, s.blocks()).getOrThrow());
            section.put("biomes", biomeCodec.encodeStart(NbtOps.INSTANCE, s.biomes()).getOrThrow());
            if (s.blockLight() != null) section.putByteArray("BlockLight", s.blockLight());
            if (s.skyLight() != null) section.putByteArray("SkyLight", s.skyLight());
            list.add(section);
        }
        tag.put("sections", list);
        final ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        NbtIo.write(tag, new DataOutputStream(out));
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ Lucid

    private static final int HAS_BLOCK_LIGHT = 1;
    private static final int HAS_SKY_LIGHT = 2;

    private static byte[] encodeLucid(final Chunk chunk) throws IOException {
        final ByteBuf raw = Unpooled.buffer(16384);
        final FriendlyByteBuf buf = new FriendlyByteBuf(raw);
        buf.writeVarInt(chunk.sections().size());
        for (final Section s : chunk.sections()) {
            buf.writeByte(s.y());
            s.blocks().write(buf);
            s.biomes().write(buf);
            buf.writeByte((s.blockLight() != null ? HAS_BLOCK_LIGHT : 0) | (s.skyLight() != null ? HAS_SKY_LIGHT : 0));
            if (s.blockLight() != null) buf.writeBytes(s.blockLight());
            if (s.skyLight() != null) buf.writeBytes(s.skyLight());
        }
        final ByteArrayOutputStream rest = new ByteArrayOutputStream(4096);
        NbtIo.write(chunk.rest(), new DataOutputStream(rest));
        buf.writeBytes(rest.toByteArray());
        final byte[] out = new byte[raw.readableBytes()];
        raw.readBytes(out);
        return out;
    }

    private static Chunk decodeLucid(final byte[] data, final PalettedContainerFactory factory) throws IOException {
        final FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
        final int count = buf.readVarInt();
        final List<Section> sections = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final byte y = buf.readByte();
            final PalettedContainer<BlockState> blocks = factory.createForBlockStates();
            blocks.read(buf);
            final PalettedContainer<Holder<Biome>> biomes = factory.createForBiomes();
            biomes.read(buf);
            final int flags = buf.readByte();
            byte[] blockLight = null, skyLight = null;
            if ((flags & HAS_BLOCK_LIGHT) != 0) {
                blockLight = new byte[2048];
                buf.readBytes(blockLight);
            }
            if ((flags & HAS_SKY_LIGHT) != 0) {
                skyLight = new byte[2048];
                buf.readBytes(skyLight);
            }
            sections.add(new Section(y, blocks, biomes, blockLight, skyLight));
        }
        final byte[] rest = new byte[buf.readableBytes()];
        buf.readBytes(rest);
        return new Chunk(NbtIo.read(new DataInputStream(new ByteArrayInputStream(rest)), NbtAccounter.unlimitedHeap()), sections);
    }

    /** Compares the decoded content: every block and biome, light arrays and the remaining NBT. */
    private static String difference(final Chunk a, final Chunk b) {
        if (!a.rest().equals(b.rest())) return "other chunk data";
        if (a.sections().size() != b.sections().size()) return "section count";
        for (int s = 0; s < a.sections().size(); s++) {
            final Section x = a.sections().get(s);
            final Section y = b.sections().get(s);
            if (x.y() != y.y()) return "section y";
            for (int i = 0; i < 4096; i++) {
                if (x.blocks().get(i & 15, (i >> 8) & 15, (i >> 4) & 15) != y.blocks().get(i & 15, (i >> 8) & 15, (i >> 4) & 15)) return "block in section " + x.y();
            }
            for (int i = 0; i < 64; i++) {
                if (!x.biomes().get(i & 3, (i >> 4) & 3, (i >> 2) & 3).equals(y.biomes().get(i & 3, (i >> 4) & 3, (i >> 2) & 3))) return "biome in section " + x.y();
            }
            if (!java.util.Arrays.equals(x.blockLight(), y.blockLight()) || !java.util.Arrays.equals(x.skyLight(), y.skyLight())) return "light in section " + x.y();
        }
        return null;
    }

    private static long total(final byte[][] data) {
        long n = 0;
        for (final byte[] d : data) n += d.length;
        return n;
    }

    private static long zstd(final byte[][] data) {
        long n = 0;
        for (final byte[] d : data) n += com.github.luben.zstd.Zstd.compress(d, 3).length;
        return n;
    }
}
