package com.dreamserver.world;

import com.mojang.serialization.Codec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.jspecify.annotations.Nullable;

/** A frozen copy of a box of blocks, with block entities and, when asked, entities. Positions start at 0, 0, 0. Never changes after it is made. */
public final class AreaModel {

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    public final int sizeX, sizeY, sizeZ;
    /** Where it was saved; null in files of the first version. */
    public record Origin(int x, int y, int z, String environment, int minY) {
    }

    @Nullable Origin origin;
    @Nullable Tag mainBiome; // where no section of the world says otherwise
    final Map<Long, Tag> biomes = new HashMap<>(); // by the section of the world they came from
    private final int sectionsX, sectionsZ;
    private final @Nullable PalettedContainer<BlockState>[] sections; // null: only air
    final List<CompoundTag> blockEntities;
    /** Data of blocks, see {@link BlockStore}: {x, y, z, b, p}. */
    final List<CompoundTag> data = new ArrayList<>();
    /** Null when the model was made without entities. */
    final @Nullable List<CompoundTag> entities;

    @SuppressWarnings("unchecked")
    AreaModel(final int sizeX, final int sizeY, final int sizeZ, final List<CompoundTag> blockEntities, final @Nullable List<CompoundTag> entities) {
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.sectionsX = sizeX + 15 >> 4;
        this.sectionsZ = sizeZ + 15 >> 4;
        this.sections = new PalettedContainer[this.sectionsX * this.sectionsZ * (sizeY + 15 >> 4)];
        this.blockEntities = blockEntities;
        this.entities = entities;
    }

    private int index(final int x, final int y, final int z) {
        return ((y >> 4) * this.sectionsZ + (z >> 4)) * this.sectionsX + (x >> 4);
    }

    BlockState get(final int x, final int y, final int z) {
        final PalettedContainer<BlockState> section = this.sections[this.index(x, y, z)];
        return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
    }

    /** Only while the model is being made. */
    void set(final PalettedContainerFactory factory, final int x, final int y, final int z, final BlockState state) {
        final int index = this.index(x, y, z);
        if (this.sections[index] == null) {
            if (state == AIR) return;
            this.sections[index] = factory.createForBlockStates();
        }
        this.sections[index].set(x & 15, y & 15, z & 15, state);
    }

    /** Whether a part of the model, with both ends included, has nothing but air. */
    boolean onlyAir(final int x1, final int y1, final int z1, final int x2, final int y2, final int z2) {
        for (int y = y1 >> 4; y <= y2 >> 4; y++) {
            for (int z = z1 >> 4; z <= z2 >> 4; z++) {
                for (int x = x1 >> 4; x <= x2 >> 4; x++) if (this.sections[(y * this.sectionsZ + z) * this.sectionsX + x] != null) return false;
            }
        }
        return true;
    }

    public boolean hasEntities() {
        return this.entities != null;
    }

    /** The most common biome that fills a whole section. */
    @Nullable Tag mainBiome() {
        if (this.mainBiome != null || this.biomes.isEmpty()) return this.mainBiome;
        final Map<Tag, Integer> counts = new HashMap<>();
        for (final Tag tag : this.biomes.values()) if (!(tag instanceof final CompoundTag compound) || !compound.contains("data")) counts.merge(tag, 1, Integer::sum);
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    /** Positions that are not air, or only those with one block. */
    long count(final net.minecraft.world.level.block.@Nullable Block only) {
        final long[] out = new long[1];
        for (final PalettedContainer<BlockState> section : this.sections) {
            if (section != null) section.count((state, amount) -> { if (only == null ? !state.isAir() : state.is(only)) out[0] += amount; });
        }
        return out[0];
    }

    public long volume() {
        return (long) this.sizeX * this.sizeY * this.sizeZ;
    }

    // ------------------------------------------------------------------ positions inside saved data

    static CompoundTag movedBlockEntity(final CompoundTag tag, final int x, final int y, final int z) {
        final CompoundTag copy = tag.copy();
        copy.putInt("x", tag.getIntOr("x", 0) + x);
        copy.putInt("y", tag.getIntOr("y", 0) + y);
        copy.putInt("z", tag.getIntOr("z", 0) + z);
        return copy;
    }

    static BlockPos position(final CompoundTag blockEntity) {
        return new BlockPos(blockEntity.getIntOr("x", 0), blockEntity.getIntOr("y", 0), blockEntity.getIntOr("z", 0));
    }

    /** Also the passengers. The identity is left out: every copy is a new entity. */
    static CompoundTag movedEntity(final CompoundTag tag, final int x, final int y, final int z) {
        final CompoundTag copy = tag.copy();
        copy.remove("UUID");
        final ListTag pos = tag.getListOrEmpty("Pos"), moved = new ListTag();
        if (pos.size() == 3) {
            moved.add(DoubleTag.valueOf(pos.getDoubleOr(0, 0) + x));
            moved.add(DoubleTag.valueOf(pos.getDoubleOr(1, 0) + y));
            moved.add(DoubleTag.valueOf(pos.getDoubleOr(2, 0) + z));
            copy.put("Pos", moved);
        }
        tag.getIntArray("block_pos").filter(at -> at.length == 3).ifPresent(at -> copy.putIntArray("block_pos", new int[] {at[0] + x, at[1] + y, at[2] + z})); // frames and paintings
        final ListTag passengers = tag.getListOrEmpty("Passengers");
        if (!passengers.isEmpty()) {
            final ListTag all = new ListTag();
            for (final Tag passenger : passengers) if (passenger instanceof final CompoundTag p) all.add(movedEntity(p, x, y, z));
            copy.put("Passengers", all);
        }
        return copy;
    }

    // ------------------------------------------------------------------ file

    private static int dataVersion() {
        return SharedConstants.getCurrentVersion().dataVersion().version();
    }

    void write(final PalettedContainerFactory factory, final Path file) throws IOException {
        final Codec<PalettedContainer<BlockState>> codec = factory.blockStatesContainerCodec();
        final CompoundTag root = new CompoundTag();
        root.putInt("DataVersion", dataVersion());
        root.putIntArray("Size", new int[] {this.sizeX, this.sizeY, this.sizeZ});
        final ListTag list = new ListTag();
        for (int i = 0; i < this.sections.length; i++) {
            if (this.sections[i] == null) continue;
            final CompoundTag section = new CompoundTag();
            section.putInt("I", i);
            section.put("Blocks", codec.encodeStart(NbtOps.INSTANCE, this.sections[i]).getOrThrow(IOException::new));
            list.add(section);
        }
        root.put("Sections", list);
        root.put("BlockEntities", list(this.blockEntities));
        if (!this.data.isEmpty()) root.put("Data", list(this.data));
        if (this.entities != null) root.put("Entities", list(this.entities));
        if (this.origin != null) {
            root.putIntArray("Origin", new int[] {this.origin.x, this.origin.y, this.origin.z, this.origin.minY});
            root.putString("Environment", this.origin.environment);
        }
        final ListTag biomes = new ListTag();
        this.biomes.forEach((at, data) -> {
            final CompoundTag biome = new CompoundTag();
            biome.putLong("At", at);
            biome.put("Data", data);
            biomes.add(biome);
        });
        root.put("Biomes", biomes);
        if (this.mainBiome != null) root.put("MainBiome", this.mainBiome);
        Files.createDirectories(file.getParent());
        final Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        NbtIo.writeCompressed(root, temporary);
        if (Files.exists(file)) Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
    }

    static AreaModel read(final PalettedContainerFactory factory, final Path file) throws IOException {
        final CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        if (root.getIntOr("DataVersion", 0) != dataVersion()) throw new IOException("the model was made in another Minecraft version; save it again");
        final int[] size = root.getIntArray("Size").orElseThrow(() -> new IOException("no size"));
        final AreaModel model = new AreaModel(size[0], size[1], size[2], compounds(root.getListOrEmpty("BlockEntities")), root.contains("Entities") ? compounds(root.getListOrEmpty("Entities")) : null);
        for (final CompoundTag section : compounds(root.getListOrEmpty("Sections"))) {
            model.sections[section.getIntOr("I", 0)] = factory.blockStatesContainerCodec().parse(NbtOps.INSTANCE, section.get("Blocks")).getOrThrow(IOException::new);
        }
        final int[] origin = root.getIntArray("Origin").orElse(null);
        if (origin != null) model.origin = new Origin(origin[0], origin[1], origin[2], root.getStringOr("Environment", "NORMAL"), origin[3]);
        model.mainBiome = root.get("MainBiome");
        model.data.addAll(compounds(root.getListOrEmpty("Data")));
        for (final CompoundTag biome : compounds(root.getListOrEmpty("Biomes"))) model.biomes.put(biome.getLongOr("At", 0), biome.get("Data"));
        return model;
    }

    private static ListTag list(final List<CompoundTag> tags) {
        final ListTag out = new ListTag();
        out.addAll(tags);
        return out;
    }

    private static List<CompoundTag> compounds(final ListTag tags) {
        final List<CompoundTag> out = new ArrayList<>();
        for (final Tag tag : tags) if (tag instanceof final CompoundTag compound) out.add(compound);
        return out;
    }
}
