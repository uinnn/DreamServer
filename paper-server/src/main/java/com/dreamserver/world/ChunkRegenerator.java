package com.dreamserver.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.Container;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

/**
 * Puts chunks back to how the seed makes them. The original terrain is generated apart, in memory, with all the
 * neighbours it depends on (trees and structures reach over borders), and then only the blocks that differ are changed
 * in the world. Nothing outside the chosen chunks is touched.
 */
final class ChunkRegenerator {

    /** No drops, no neighbour updates, no block entity side effects, and clients get the whole chunk at the end. */
    static final int FLAGS = Block.UPDATE_SKIP_ALL_SIDEEFFECTS | Block.UPDATE_INVISIBLE;

    /** What a chunk should look like: the original terrain, or a copy of the chunk before it was changed. */
    record Image(ChunkPos pos, LevelChunkSection[] sections, List<CompoundTag> blockEntities, List<CompoundTag> entities, @Nullable ProtoChunk generated) {
    }

    private ChunkRegenerator() {
    }

    // ------------------------------------------------------------------ the original terrain (worker thread)

    /** A chunk of the private grid, in the shape the generator expects. */
    private static final class Cell extends GenerationChunkHolder {
        private final ProtoChunk chunk;

        Cell(final ProtoChunk chunk) {
            super(chunk.getPos());
            this.chunk = chunk;
        }

        @Override
        public ChunkAccess getChunkIfPresentUnchecked(final ChunkStatus status) {
            return this.chunk;
        }

        @Override
        public ChunkAccess getChunkIfPresent(final ChunkStatus status) {
            return this.chunk;
        }

        @Override
        public ChunkAccess getLatestChunk() {
            return this.chunk;
        }

        @Override
        public ChunkStatus getPersistedStatus() {
            return this.chunk.getPersistedStatus();
        }

        @Override
        public ChunkStatus getLatestStatus() {
            return this.chunk.getPersistedStatus();
        }

        @Override
        protected void addSaveDependency(final CompletableFuture<?> sync) {
        }

        @Override
        public int getTicketLevel() {
            return 0;
        }

        @Override
        public int getQueueLevel() {
            return 0;
        }
    }

    static List<Image> generate(final ServerLevel level, final int centerX, final int centerZ, final int radius) {
        final WorldGenContext context = level.getChunkSource().chunkMap.worldGenContext;
        final ChunkStep features = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES);
        final int decorated = radius + 1; // the neighbours' trees and ores reach into our chunks
        final int grid = decorated + features.getAccumulatedRadiusOf(ChunkStatus.EMPTY);
        final StaticCache2D<GenerationChunkHolder> cells = StaticCache2D.create(centerX, centerZ, grid, (x, z) ->
            new Cell(new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY, level, level.palettedContainerFactory(), null)));
        for (final ChunkStatus status : ChunkStatus.getStatusList()) {
            if (status == ChunkStatus.EMPTY || status.isAfter(ChunkStatus.FEATURES)) continue;
            final ChunkStep step = ChunkPyramid.GENERATION_PYRAMID.getStepTo(status);
            final int reach = decorated + features.getAccumulatedRadiusOf(status);
            for (int z = centerZ - reach; z <= centerZ + reach; z++) {
                for (int x = centerX - reach; x <= centerX + reach; x++) step.apply(context, cells, cells.get(x, z).getLatestChunk()).join();
            }
        }
        final ChunkStep spawn = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.SPAWN);
        final List<Image> out = new ArrayList<>();
        for (int z = centerZ - radius; z <= centerZ + radius; z++) {
            for (int x = centerX - radius; x <= centerX + radius; x++) {
                final ProtoChunk chunk = (ProtoChunk) cells.get(x, z).getLatestChunk();
                context.generator().spawnOriginalMobs(new WorldGenRegion(level, cells, spawn, chunk)); // only used when entities are asked for
                out.add(new Image(chunk.getPos(), chunk.getSections(), blockEntities(level, chunk), List.copyOf(chunk.getEntities()), chunk));
            }
        }
        return out;
    }

    private static List<CompoundTag> blockEntities(final ServerLevel level, final ChunkAccess chunk) {
        final List<CompoundTag> out = new ArrayList<>();
        for (final BlockPos pos : chunk.getBlockEntitiesPos()) {
            final CompoundTag tag = chunk.getBlockEntityNbtForSaving(pos, level.registryAccess());
            if (tag != null) out.add(tag);
        }
        return out;
    }

    /** A copy of the chunk as it is now, for undo. */
    static Image copy(final ServerLevel level, final LevelChunk chunk) {
        final LevelChunkSection[] sections = chunk.getSections(), copy = new LevelChunkSection[sections.length];
        for (int i = 0; i < sections.length; i++) copy[i] = sections[i].copy();
        return new Image(chunk.getPos(), copy, blockEntities(level, chunk), List.of(), null);
    }

    // ------------------------------------------------------------------ the world (server thread)

    /** {blocks that differ, containers with items that would be lost}; counts every "now → then" in {@code kinds}. */
    static int[] difference(final ServerLevel level, final Image image, final java.util.Map<String, Integer> kinds) {
        final LevelChunk chunk = level.getChunk(image.pos.x(), image.pos.z());
        int blocks = 0, containers = 0;
        final LevelChunkSection[] now = chunk.getSections();
        for (int s = 0; s < now.length; s++) {
            if (now[s].hasOnlyAir() && image.sections[s].hasOnlyAir()) continue;
            for (int i = 0; i < 4096; i++) {
                final BlockState old = now[s].getBlockState(i & 15, i >> 8, (i >> 4) & 15), wanted = image.sections[s].getBlockState(i & 15, i >> 8, (i >> 4) & 15);
                if (old == wanted) continue;
                blocks++;
                kinds.merge(name(old) + " → " + name(wanted), 1, Integer::sum);
            }
        }
        for (final BlockEntity blockEntity : chunk.getBlockEntities().values()) {
            if (blockEntity instanceof final Container container && !container.isEmpty()) containers++;
        }
        return new int[] {blocks, containers};
    }

    private static String name(final BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    /** Changes one chunk a little at a time: {@link #run} goes on until its time is over. */
    static final class Change {
        private final ServerLevel level;
        private final Image image;
        private int at; // section * 4096 + block
        int changed;

        Change(final ServerLevel level, final Image image) {
            this.level = level;
            this.image = image;
        }

        /** True when the chunk is finished. */
        boolean run(final long deadline) {
            final ChunkPos pos = this.image.pos;
            final LevelChunk chunk = this.level.getChunk(pos.x(), pos.z());
            final LevelChunkSection[] now = chunk.getSections();
            final int minY = this.level.getMinY();
            final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            while (this.at < now.length * 4096) {
                final int s = this.at >> 12, i = this.at & 4095, x = i & 15, y = i >> 8, z = (i >> 4) & 15;
                if (i == 0 && now[s].hasOnlyAir() && this.image.sections[s].hasOnlyAir()) {
                    this.at += 4096;
                    continue;
                }
                this.at++;
                final BlockState wanted = this.image.sections[s].getBlockState(x, y, z);
                if (now[s].getBlockState(x, y, z) != wanted) {
                    this.level.setBlock(at.set(pos.getMinBlockX() + x, minY + s * 16 + y, pos.getMinBlockZ() + z), wanted, FLAGS);
                    this.changed++;
                }
                if ((this.at & 255) == 0 && System.nanoTime() > deadline) return false;
            }
            this.finish(chunk, now);
            return true;
        }

        private void finish(final LevelChunk chunk, final LevelChunkSection[] now) {
            for (int s = 0; s < now.length; s++) {
                for (int i = 0; i < 64; i++) {
                    final Holder<Biome> biome = this.image.sections[s].getNoiseBiome(i & 3, i >> 4, (i >> 2) & 3);
                    if (!now[s].getNoiseBiome(i & 3, i >> 4, (i >> 2) & 3).equals(biome)) now[s].setNoiseBiome(i & 3, i >> 4, (i >> 2) & 3, biome);
                }
            }
            for (final CompoundTag tag : this.image.blockEntities) {
                final BlockPos pos = new BlockPos(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0));
                final BlockEntity blockEntity = BlockEntity.loadStatic(pos, chunk.getBlockState(pos), tag, this.level.registryAccess());
                if (blockEntity != null) this.level.setBlockEntity(blockEntity);
            }
            if (this.image.generated != null) this.settle(chunk);
            chunk.markUnsaved();
            this.level.getWorld().refreshChunk(chunk.getPos().x(), chunk.getPos().z());
        }

        /** What the game does when a new chunk is first used: springs start to flow, fences and vines connect. */
        private void settle(final LevelChunk chunk) {
            final var lists = this.image.generated.getPostProcessing();
            for (int s = 0; s < lists.length; s++) {
                if (lists[s] == null) continue;
                for (final short packed : lists[s].toShortArray()) {
                    final BlockPos pos = ProtoChunk.unpackOffsetCoordinates(packed, chunk.getSectionYFromSectionIndex(s), chunk.getPos());
                    final BlockState state = chunk.getBlockState(pos);
                    final FluidState fluid = state.getFluidState();
                    if (!fluid.isEmpty()) this.level.scheduleTick(pos, fluid.getType(), fluid.getType().getTickDelay(this.level));
                    if (!(state.getBlock() instanceof LiquidBlock)) {
                        final BlockState connected = Block.updateFromNeighbourShapes(state, this.level, pos);
                        if (connected != state) this.level.setBlock(pos, connected, FLAGS);
                    }
                }
            }
        }
    }
}
