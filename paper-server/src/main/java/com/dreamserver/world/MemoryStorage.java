package com.dreamserver.world;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.jspecify.annotations.Nullable;

/**
 * Takes the place of the region files of a world that lives only in memory (see {@link Instances}): what was saved in this
 * world, or else the model. Used by the chunk threads.
 */
public final class MemoryStorage {

    /** One kind of data (chunks, entities, points of interest) of one world. */
    private static final CompoundTag NOTHING = new CompoundTag();

    private final Map<Long, CompoundTag> saved = new ConcurrentHashMap<>();
    private final String type;
    private final ModelChunks model;

    private MemoryStorage(final String type, final ModelChunks model) {
        this.type = type;
        this.model = model;
    }

    private static final Map<ResourceKey<Level>, Map<String, MemoryStorage>> WORLDS = new ConcurrentHashMap<>();

    static void open(final ResourceKey<Level> world, final ModelChunks model) {
        WORLDS.put(world, Map.of("chunk", new MemoryStorage("chunk", model), "entities", new MemoryStorage("entities", model), "poi", new MemoryStorage("poi", model)));
    }

    static void close(final ResourceKey<Level> world) {
        WORLDS.remove(world);
    }

    public static boolean has(final ResourceKey<Level> world) {
        return !WORLDS.isEmpty() && WORLDS.containsKey(world);
    }

    /** Null for every normal world. */
    public static @Nullable MemoryStorage of(final RegionStorageInfo info) {
        final Map<String, MemoryStorage> world = WORLDS.get(info.dimension());
        return world == null ? null : world.get(info.type());
    }

    /** The caller may change what it gets. */
    public @Nullable CompoundTag read(final int x, final int z) {
        final CompoundTag own = this.saved.get(ChunkPos.pack(x, z));
        if (own != null) return own == NOTHING ? null : own.copy();
        final CompoundTag original = switch (this.type) {
            case "chunk" -> this.model.chunk(x, z);
            case "entities" -> this.model.entities(x, z);
            default -> null; // points of interest are found again from the blocks
        };
        return original == null ? null : original.copy();
    }

    public void write(final int x, final int z, final @Nullable CompoundTag given) {
        final boolean chunk = this.type.equals("chunk");
        final CompoundTag tag = given != null && chunk ? com.dreamserver.storage.LucidChunks.materialize(given) : given; // plain data, whatever the format on disk is
        // the same as the model: nothing to keep, light is made again when it is needed
        if (tag == null ? !this.type.equals("entities") || this.model.entities(x, z) == null : chunk && this.model.same(x, z, tag)) this.saved.remove(ChunkPos.pack(x, z));
        else this.saved.put(ChunkPos.pack(x, z), tag == null ? NOTHING : tag);
    }

    /** {chunks kept, bytes} of everything this world does not share. */
    static long[] size(final ResourceKey<Level> world) {
        final long[] out = new long[2];
        for (final MemoryStorage storage : WORLDS.getOrDefault(world, Map.of()).values()) {
            if (storage.type.equals("chunk")) out[0] = storage.saved.size();
            for (final CompoundTag tag : storage.saved.values()) out[1] += tag.sizeInBytes();
        }
        return out;
    }

    /** A model in the shape of saved chunks, made once and shared by all worlds that use it. Around it there is nothing. */
    static final class ModelChunks {

        final AreaModel model;
        private final AreaModel.Origin origin;
        private final PalettedContainerFactory factory;
        private final Map<Long, CompoundTag> chunks = new ConcurrentHashMap<>();

        ModelChunks(final AreaModel model, final PalettedContainerFactory factory) {
            this.model = model;
            this.origin = model.origin;
            this.factory = factory;
        }

        private boolean touches(final int x, final int z) {
            return x >= this.origin.x() >> 4 && x <= this.origin.x() + this.model.sizeX - 1 >> 4 && z >= this.origin.z() >> 4 && z <= this.origin.z() + this.model.sizeZ - 1 >> 4;
        }

        CompoundTag chunk(final int x, final int z) {
            return this.touches(x, z) ? this.chunks.computeIfAbsent(ChunkPos.pack(x, z), key -> this.build(x, z)) : this.empty(x, z);
        }

        private CompoundTag empty(final int x, final int z) {
            final CompoundTag tag = NbtUtils.addCurrentDataVersion(new CompoundTag());
            tag.putInt("xPos", x);
            tag.putInt("yPos", this.origin.minY() >> 4);
            tag.putInt("zPos", z);
            tag.putString("status", "minecraft:full");
            tag.put("sections", new ListTag());
            tag.put("block_entities", new ListTag());
            return tag;
        }

        private CompoundTag build(final int x, final int z) {
            final CompoundTag tag = this.empty(x, z);
            final ListTag sections = tag.getListOrEmpty("sections");
            final int ox = this.origin.x(), oy = this.origin.y(), oz = this.origin.z();
            final int x1 = Math.max(x << 4, ox), x2 = Math.min((x << 4) + 15, ox + this.model.sizeX - 1), z1 = Math.max(z << 4, oz), z2 = Math.min((z << 4) + 15, oz + this.model.sizeZ - 1);
            for (int s = oy >> 4; s <= oy + this.model.sizeY - 1 >> 4; s++) {
                final int y1 = Math.max(s << 4, oy), y2 = Math.min((s << 4) + 15, oy + this.model.sizeY - 1);
                final CompoundTag section = new CompoundTag();
                section.putByte("Y", (byte) s);
                if (!this.model.onlyAir(x1 - ox, y1 - oy, z1 - oz, x2 - ox, y2 - oy, z2 - oz)) {
                    final PalettedContainer<BlockState> blocks = this.factory.createForBlockStates();
                    for (int by = y1; by <= y2; by++) {
                        for (int bz = z1; bz <= z2; bz++) {
                            for (int bx = x1; bx <= x2; bx++) blocks.set(bx & 15, by & 15, bz & 15, this.model.get(bx - ox, by - oy, bz - oz));
                        }
                    }
                    section.put("block_states", this.factory.blockStatesContainerCodec().encodeStart(NbtOps.INSTANCE, blocks).getOrThrow());
                }
                final Tag biomes = this.model.biomes.getOrDefault(SectionPos.asLong(x, s, z), this.model.mainBiome);
                if (biomes != null) section.put("biomes", biomes);
                if (section.size() > 1) sections.add(section);
            }
            final ListTag blockEntities = tag.getListOrEmpty("block_entities");
            for (final CompoundTag saved : this.model.blockEntities) {
                final BlockPos pos = AreaModel.position(saved).offset(ox, oy, oz);
                if (pos.getX() >> 4 == x && pos.getZ() >> 4 == z) blockEntities.add(AreaModel.movedBlockEntity(saved, ox, oy, oz));
            }
            final CompoundTag data = BlockStore.chunkTag(this.model.data, ox, oy, oz, x, z);
            if (data != null) {
                final CompoundTag values = new CompoundTag();
                values.put(BlockStore.KEY, data);
                tag.put("ChunkBukkitValues", values);
            }
            return tag;
        }

        /** Whether a saved chunk has nothing that the model does not have. When in doubt it is different. */
        boolean same(final int x, final int z, final CompoundTag tag) {
            try {
                return this.compare(x, z, tag);
            } catch (final RuntimeException ex) { // unreadable: kept as it is
                return false;
            }
        }

        private boolean compare(final int x, final int z, final CompoundTag tag) {
            if (!tag.getListOrEmpty("block_ticks").isEmpty() || !tag.getListOrEmpty("fluid_ticks").isEmpty()) return false;
            final CompoundTag original = this.chunk(x, z);
            if (!tag.getCompoundOrEmpty("ChunkBukkitValues").equals(original.getCompoundOrEmpty("ChunkBukkitValues"))) return false;
            if (!byPosition(tag).equals(byPosition(original))) return false;
            final Map<Byte, CompoundTag> now = sections(tag), before = sections(original);
            if (!now.keySet().containsAll(before.keySet())) return false;
            for (final Map.Entry<Byte, CompoundTag> entry : now.entrySet()) {
                final CompoundTag section = entry.getValue(), other = before.getOrDefault(entry.getKey(), NOTHING);
                final Tag blocks = section.get("block_states"), otherBlocks = other.get("block_states"), biomes = section.get("biomes"), otherBiomes = other.get("biomes");
                if (blocks != null && !blocks.equals(otherBlocks)) { // the same blocks can be written in different ways
                    final var a = this.factory.blockStatesContainerCodec().parse(NbtOps.INSTANCE, blocks).getOrThrow();
                    final var b = otherBlocks == null ? this.factory.createForBlockStates() : this.factory.blockStatesContainerCodec().parse(NbtOps.INSTANCE, otherBlocks).getOrThrow();
                    for (int i = 0; i < 4096; i++) if (a.get(i & 15, i >> 8, i >> 4 & 15) != b.get(i & 15, i >> 8, i >> 4 & 15)) return false;
                }
                if (biomes != null && !biomes.equals(otherBiomes)) {
                    final var a = this.factory.biomeContainerCodec().parse(NbtOps.INSTANCE, biomes).getOrThrow();
                    final var b = otherBiomes == null ? this.factory.createForBiomes() : this.factory.biomeContainerCodec().parse(NbtOps.INSTANCE, otherBiomes).getOrThrow();
                    for (int i = 0; i < 64; i++) if (!a.get(i & 3, i >> 4, i >> 2 & 3).equals(b.get(i & 3, i >> 4, i >> 2 & 3))) return false;
                }
            }
            return true;
        }

        private static Map<Byte, CompoundTag> sections(final CompoundTag chunk) {
            final Map<Byte, CompoundTag> out = new HashMap<>();
            for (final Tag tag : chunk.getListOrEmpty("sections")) if (tag instanceof final CompoundTag section) out.put(section.getByteOr("Y", (byte) 0), section);
            return out;
        }

        private static Map<BlockPos, CompoundTag> byPosition(final CompoundTag chunk) {
            final Map<BlockPos, CompoundTag> out = new HashMap<>();
            for (final Tag tag : chunk.getListOrEmpty("block_entities")) if (tag instanceof final CompoundTag blockEntity) out.put(AreaModel.position(blockEntity), blockEntity);
            return out;
        }

        @Nullable CompoundTag entities(final int x, final int z) {
            final List<CompoundTag> all = this.model.entities;
            if (all == null || !this.touches(x, z)) return null;
            final ListTag here = new ListTag();
            for (final CompoundTag saved : all) {
                final ListTag pos = saved.getListOrEmpty("Pos");
                if ((int) Math.floor(pos.getDoubleOr(0, 0) + this.origin.x()) >> 4 == x && (int) Math.floor(pos.getDoubleOr(2, 0) + this.origin.z()) >> 4 == z) here.add(AreaModel.movedEntity(saved, this.origin.x(), this.origin.y(), this.origin.z()));
            }
            if (here.isEmpty()) return null;
            final CompoundTag tag = NbtUtils.addCurrentDataVersion(new CompoundTag());
            tag.put("Position", new IntArrayTag(new int[] {x, z}));
            tag.put("Entities", here);
            return tag;
        }
    }
}
