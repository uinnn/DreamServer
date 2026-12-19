package com.dreamserver.world;

import com.dreamserver.api.data.BlockDataLostEvent;
import com.dreamserver.api.data.DreamBlock;
import com.dreamserver.api.data.DreamData;
import io.papermc.paper.persistence.PersistentDataContainerView;
import io.papermc.paper.persistence.PersistentDataKey;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer;
import org.bukkit.craftbukkit.persistence.CraftPersistentDataTypeRegistry;
import org.jspecify.annotations.Nullable;

/**
 * The data of the blocks of one chunk, see {@link DreamBlock}. A chunk without any has no store, so it costs nothing. It is
 * saved as one entry of the chunk's own data container, {@value #KEY}. Server thread only once the chunk is loaded.
 */
public final class BlockStore {

    static final String KEY = "dreamserver:blocks";
    private static final String BLOCK = "b", PLACE = "p";
    private static final CraftPersistentDataTypeRegistry TYPES = new CraftPersistentDataTypeRegistry();

    private static final class Entry {
        @Nullable CraftPersistentDataContainer block, place;

        boolean isEmpty() {
            return (this.block == null || this.block.isEmpty()) && (this.place == null || this.place.isEmpty());
        }
    }

    private record Lost(ServerLevel level, BlockPos pos, BlockState old, CraftPersistentDataContainer data) {
    }

    private static final List<Lost> LOST = new ArrayList<>();

    private final Int2ObjectOpenHashMap<Entry> entries = new Int2ObjectOpenHashMap<>();
    private boolean changed;

    private BlockStore() {
    }

    private static int pack(final BlockPos pos) {
        return pos.getX() & 15 | (pos.getZ() & 15) << 4 | pos.getY() + 2048 << 8;
    }

    private static BlockPos unpack(final int packed, final ChunkAccess chunk) {
        return new BlockPos(chunk.getPos().getMinBlockX() + (packed & 15), (packed >> 8) - 2048, chunk.getPos().getMinBlockZ() + (packed >> 4 & 15));
    }

    // ------------------------------------------------------------------ with the chunk

    private static CraftPersistentDataContainer container(final CompoundTag tag) {
        final CraftPersistentDataContainer out = new CraftPersistentDataContainer(TYPES);
        out.putAll(tag);
        return out;
    }

    /** Before anybody else sees the chunk. */
    public static void load(final ChunkAccess chunk) {
        if (!(chunk instanceof final LevelChunk level) || !(chunk.persistentDataContainer.getRaw().get(KEY) instanceof final CompoundTag all)) return;
        final BlockStore store = new BlockStore();
        for (final String key : all.keySet()) {
            final CompoundTag saved = all.getCompoundOrEmpty(key);
            final Entry entry = new Entry();
            if (saved.contains(BLOCK)) entry.block = container(saved.getCompoundOrEmpty(BLOCK));
            if (saved.contains(PLACE)) entry.place = container(saved.getCompoundOrEmpty(PLACE));
            try {
                store.entries.put(Integer.parseInt(key), entry);
            } catch (final NumberFormatException ignored) { // not ours
            }
        }
        level.dreamData = store;
    }

    /** Before the chunk is saved. */
    public static void save(final ChunkAccess chunk) {
        if (!(chunk instanceof final LevelChunk level) || level.dreamData == null || !level.dreamData.changed) return;
        final BlockStore store = level.dreamData;
        store.entries.int2ObjectEntrySet().removeIf(e -> e.getValue().isEmpty());
        if (store.entries.isEmpty()) chunk.persistentDataContainer.getRaw().remove(KEY);
        else chunk.persistentDataContainer.getRaw().put(KEY, store.tag());
        store.changed = false;
    }

    private static CompoundTag tag(final @Nullable CraftPersistentDataContainer block, final @Nullable CraftPersistentDataContainer place) {
        final CompoundTag out = new CompoundTag();
        if (block != null && !block.isEmpty()) out.put(BLOCK, block.toTagCompound());
        if (place != null && !place.isEmpty()) out.put(PLACE, place.toTagCompound());
        return out;
    }

    private CompoundTag tag() {
        final CompoundTag out = new CompoundTag();
        for (final Int2ObjectMap.Entry<Entry> entry : this.entries.int2ObjectEntrySet()) out.put(Integer.toString(entry.getIntKey()), tag(entry.getValue().block, entry.getValue().place));
        return out;
    }

    private static void touch(final LevelChunk chunk) {
        chunk.dreamData.changed = true;
        chunk.markUnsaved();
    }

    // ------------------------------------------------------------------ when the block changes

    /** From the chunk, after the block is another one or looks different. */
    public void changed(final LevelChunk chunk, final BlockPos pos, final BlockState old, final BlockState now) {
        if (old.getBlock() == now.getBlock()) return;
        final int key = pack(pos);
        final Entry entry = this.entries.get(key);
        if (entry == null || entry.block == null || now.is(Blocks.MOVING_PISTON) || old.is(Blocks.MOVING_PISTON) && !now.isAir() || sameThing(old, now)) return;
        final CraftPersistentDataContainer data = entry.block;
        entry.block = null;
        if (entry.isEmpty()) this.entries.remove(key);
        touch(chunk);
        if (!data.isEmpty() && chunk.getLevel() instanceof final ServerLevel level && BlockDataLostEvent.getHandlerList().getRegisteredListeners().length > 0) LOST.add(new Lost(level, pos.immutable(), old, data));
    }

    /** The same block for a player, although the game uses another one: old copper, stripped logs, grass on dirt, hard concrete. */
    static boolean sameThing(final BlockState old, final BlockState now) {
        if (soil(old) && soil(now)) return true;
        final Block a = copper(old.getBlock()), b = copper(now.getBlock());
        if (a == b) return true;
        final String from = BuiltInRegistries.BLOCK.getKey(old.getBlock()).getPath(), to = BuiltInRegistries.BLOCK.getKey(now.getBlock()).getPath();
        return to.equals("stripped_" + from) || from.endsWith("_concrete_powder") && from.equals(to + "_powder");
    }

    private static boolean soil(final BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM) || state.is(Blocks.FARMLAND) || state.is(Blocks.DIRT_PATH);
    }

    private static Block copper(final Block block) {
        Block out = HoneycombItem.WAX_OFF_BY_BLOCK.get().getOrDefault(block, block);
        for (Optional<Block> before = WeatheringCopper.getPrevious(out); before.isPresent(); before = WeatheringCopper.getPrevious(out)) out = before.get();
        return out;
    }

    /** Start of the tick: tells plugins what was lost in the one before. */
    static void tick() {
        if (LOST.isEmpty()) return;
        final List<Lost> lost = List.copyOf(LOST);
        LOST.clear();
        for (final Lost l : lost) new BlockDataLostEvent(CraftBlock.at(l.level, l.pos), l.old.asBlockData(), l.data).callEvent();
    }

    // ------------------------------------------------------------------ when the block moves

    private static @Nullable CraftPersistentDataContainer take(final Level level, final BlockPos pos) {
        final LevelChunk chunk = level.getChunkAt(pos);
        final Entry entry = chunk.dreamData == null ? null : chunk.dreamData.entries.get(pack(pos));
        if (entry == null || entry.block == null) return null;
        final CraftPersistentDataContainer out = entry.block;
        entry.block = null;
        if (entry.isEmpty()) chunk.dreamData.entries.remove(pack(pos));
        touch(chunk);
        return out;
    }

    private static void put(final Level level, final BlockPos pos, final CraftPersistentDataContainer data) {
        final LevelChunk chunk = level.getChunkAt(pos);
        entry(chunk, pos).block = data;
        touch(chunk);
    }

    private static Entry entry(final LevelChunk chunk, final BlockPos pos) {
        if (chunk.dreamData == null) chunk.dreamData = new BlockStore();
        return chunk.dreamData.entries.computeIfAbsent(pack(pos), k -> new Entry());
    }

    /** A piston is about to move these blocks; null when none has data. */
    public static @Nullable Map<BlockPos, CraftPersistentDataContainer> lift(final Level level, final List<BlockPos> blocks) {
        Map<BlockPos, CraftPersistentDataContainer> out = null;
        for (final BlockPos pos : blocks) {
            final CraftPersistentDataContainer data = take(level, pos);
            if (data == null) continue;
            if (out == null) out = new HashMap<>();
            out.put(pos.immutable(), data);
        }
        return out;
    }

    public static void drop(final Level level, final @Nullable Map<BlockPos, CraftPersistentDataContainer> lifted, final Direction direction) {
        if (lifted != null) lifted.forEach((pos, data) -> put(level, pos.relative(direction), data));
    }

    private static final String FALLING = "dreamserver:block";

    /** The block becomes a falling one. */
    public static void fall(final Level level, final BlockPos pos, final Entity entity) {
        final CraftPersistentDataContainer data = take(level, pos);
        if (data != null) entity.getBukkitEntity().getPersistentDataContainer().put(FALLING, data.toTagCompound());
    }

    public static void land(final Level level, final BlockPos pos, final Entity entity) {
        if (entity.getBukkitEntity().getPersistentDataContainer().getRaw().get(FALLING) instanceof final CompoundTag data) put(level, pos, container(data));
    }

    // ------------------------------------------------------------------ models and areas

    /** The data of a box with positions relative to its corner, in the form {x, y, z, b, p}. */
    static List<CompoundTag> copy(final LevelChunk chunk, final BlockPos min, final BlockPos max) {
        if (chunk.dreamData == null) return List.of();
        final List<CompoundTag> out = new ArrayList<>();
        for (final Int2ObjectMap.Entry<Entry> entry : chunk.dreamData.entries.int2ObjectEntrySet()) {
            final BlockPos pos = unpack(entry.getIntKey(), chunk);
            if (entry.getValue().isEmpty() || !Areas.inside(pos, min, max)) continue;
            final CompoundTag tag = tag(entry.getValue().block, entry.getValue().place).copy();
            tag.putInt("x", pos.getX() - min.getX());
            tag.putInt("y", pos.getY() - min.getY());
            tag.putInt("z", pos.getZ() - min.getZ());
            out.add(tag);
        }
        return out;
    }

    /** Makes the data of a box like the model again. {@code wanted} has the positions of the world. */
    static void restore(final LevelChunk chunk, final List<BlockPos> clear, final Map<BlockPos, CompoundTag> wanted) {
        boolean changed = false;
        for (final BlockPos pos : clear) if (!wanted.containsKey(pos) && chunk.dreamData.entries.remove(pack(pos)) != null) changed = true;
        for (final Map.Entry<BlockPos, CompoundTag> w : wanted.entrySet()) {
            final Entry now = chunk.dreamData == null ? null : chunk.dreamData.entries.get(pack(w.getKey()));
            final CompoundTag block = w.getValue().getCompoundOrEmpty(BLOCK), place = w.getValue().getCompoundOrEmpty(PLACE);
            if (now != null && tag(now.block, now.place).equals(strip(w.getValue()))) continue;
            final Entry entry = entry(chunk, w.getKey());
            entry.block = block.isEmpty() ? null : container(block.copy());
            entry.place = place.isEmpty() ? null : container(place.copy());
            changed = true;
        }
        if (changed) touch(chunk);
    }

    private static CompoundTag strip(final CompoundTag tag) {
        final CompoundTag out = new CompoundTag();
        for (final String key : List.of(BLOCK, PLACE)) if (tag.contains(key)) out.put(key, tag.get(key));
        return out;
    }

    static List<BlockPos> positions(final LevelChunk chunk, final BlockPos min, final BlockPos max) {
        if (chunk.dreamData == null) return List.of();
        return chunk.dreamData.entries.keySet().intStream().mapToObj(key -> unpack(key, chunk)).filter(pos -> Areas.inside(pos, min, max)).toList();
    }

    /** The saved form for a chunk that is made from a model. */
    static @Nullable CompoundTag chunkTag(final List<CompoundTag> data, final int offsetX, final int offsetY, final int offsetZ, final int chunkX, final int chunkZ) {
        final CompoundTag out = new CompoundTag();
        for (final CompoundTag tag : data) {
            final BlockPos pos = AreaModel.position(tag).offset(offsetX, offsetY, offsetZ);
            if (pos.getX() >> 4 == chunkX && pos.getZ() >> 4 == chunkZ) out.put(Integer.toString(pack(pos)), strip(tag).copy());
        }
        return out.isEmpty() ? null : out;
    }

    // ------------------------------------------------------------------ the API

    private static final CraftPersistentDataContainer NOTHING = new CraftPersistentDataContainer(TYPES);

    /** One of the two containers of a position. Looks it up every time, so it can be kept. */
    private static class Data implements DreamData {
        final ServerLevel level;
        final BlockPos pos;
        private final boolean place;

        Data(final ServerLevel level, final BlockPos pos, final boolean place) {
            this.level = level;
            this.pos = pos;
            this.place = place;
        }

        private LevelChunk chunk() {
            if (!org.bukkit.Bukkit.isPrimaryThread()) throw new IllegalStateException("block data is only for the main thread");
            return this.level.getChunkAt(this.pos);
        }

        private CraftPersistentDataContainer read() {
            final BlockStore store = this.chunk().dreamData;
            final Entry entry = store == null ? null : store.entries.get(pack(this.pos));
            final CraftPersistentDataContainer found = entry == null ? null : this.place ? entry.place : entry.block;
            return found == null ? NOTHING : found;
        }

        @Override
        public <T> @Nullable T get(final PersistentDataKey<T> key) {
            final CraftPersistentDataContainer data = this.read();
            return data.isEmpty() ? null : data.get(key);
        }

        @Override
        public <T> void set(final PersistentDataKey<T> key, final @Nullable T value) {
            if (value == null) {
                final CraftPersistentDataContainer data = this.read();
                if (!data.has(key.key())) return;
                data.remove(key.key());
                touch(this.chunk());
                this.tell(key.key());
                return;
            }
            if (this.pos.getY() < this.level.getMinY() || this.pos.getY() > this.level.getMaxY()) throw new IllegalArgumentException("there are no blocks at the height " + this.pos.getY());
            final LevelChunk chunk = this.chunk();
            if (!this.place && chunk.getBlockState(this.pos).isAir()) throw new IllegalArgumentException("there is no block at " + this.pos.toShortString() + "; use place() for data of a position");
            final Entry entry = entry(chunk, this.pos);
            CraftPersistentDataContainer data = this.place ? entry.place : entry.block;
            if (data == null) {
                data = new CraftPersistentDataContainer(TYPES);
                if (this.place) entry.place = data;
                else entry.block = data;
            }
            data.set(key.key(), key.dataType(), value);
            touch(chunk);
            this.tell(key.key());
        }

        private void tell(final @Nullable NamespacedKey key) {
            if (com.dreamserver.api.data.BlockDataChangeEvent.getHandlerList().getRegisteredListeners().length > 0) new com.dreamserver.api.data.BlockDataChangeEvent(CraftBlock.at(this.level, this.pos), key, this.place).callEvent();
        }

        @Override
        public boolean has(final PersistentDataKey<?> key) {
            return this.read().has(key.key());
        }

        @Override
        public Set<NamespacedKey> keys() {
            return this.read().getKeys();
        }

        @Override
        public boolean isEmpty() {
            return this.read().isEmpty();
        }

        @Override
        public void clear() {
            final CraftPersistentDataContainer data = this.read();
            if (data.isEmpty()) return;
            data.clear();
            touch(this.chunk());
            this.tell(null);
        }

        @Override
        public PersistentDataContainerView view() {
            final CraftPersistentDataContainer copy = new CraftPersistentDataContainer(TYPES);
            copy.putAll(this.read().getRaw());
            return copy;
        }
    }

    private static final class BlockView extends Data implements DreamBlock {
        BlockView(final ServerLevel level, final BlockPos pos) {
            super(level, pos, false);
        }

        @Override
        public org.bukkit.block.Block block() {
            return CraftBlock.at(this.level, this.pos);
        }

        @Override
        public DreamData place() {
            return new Data(this.level, this.pos, true);
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof final BlockView view && view.level == this.level && view.pos.equals(this.pos);
        }

        @Override
        public int hashCode() {
            return this.pos.hashCode();
        }

        @Override
        public String toString() {
            return "DreamBlock[" + this.pos.toShortString() + " " + this.keys() + "]";
        }
    }

    /** Key and value as text, for /dream check. */
    public static Map<String, String> describe(final ServerLevel level, final BlockPos pos) {
        final BlockStore store = level.getChunkAt(pos).dreamData;
        final Entry entry = store == null ? null : store.entries.get(pack(pos));
        final Map<String, String> out = new java.util.TreeMap<>();
        if (entry == null) return out;
        if (entry.block != null) entry.block.getRaw().forEach((key, value) -> out.put(key, value.toString()));
        if (entry.place != null) entry.place.getRaw().forEach((key, value) -> out.put(key + " (place)", value.toString()));
        return out;
    }

    static DreamBlock view(final ServerLevel level, final BlockPos pos) {
        return new BlockView(level, pos);
    }

    static List<DreamBlock> find(final ServerLevel level, final LevelChunk chunk, final PersistentDataKey<?> key) {
        if (chunk.dreamData == null) return List.of();
        final List<DreamBlock> out = new ArrayList<>();
        for (final Int2ObjectMap.Entry<Entry> entry : chunk.dreamData.entries.int2ObjectEntrySet()) {
            final Entry e = entry.getValue();
            if (e.block != null && e.block.has(key.key()) || e.place != null && e.place.has(key.key())) out.add(view(level, unpack(entry.getIntKey(), chunk)));
        }
        return out;
    }

    static List<DreamBlock> find(final ServerLevel level, final Location center, final double distance, final PersistentDataKey<?> key) {
        final List<DreamBlock> out = new ArrayList<>();
        final int x1 = (int) Math.floor(center.getX() - distance) >> 4, x2 = (int) Math.floor(center.getX() + distance) >> 4, z1 = (int) Math.floor(center.getZ() - distance) >> 4, z2 = (int) Math.floor(center.getZ() + distance) >> 4;
        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                final LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk != null) out.addAll(find(level, chunk, key));
            }
        }
        out.removeIf(block -> distance(block, center) > distance * distance);
        out.sort(Comparator.comparingDouble(block -> distance(block, center)));
        return out;
    }

    private static double distance(final DreamBlock block, final Location center) {
        return ((BlockView) block).pos.distToCenterSqr(center.getX(), center.getY(), center.getZ());
    }
}
