package com.dreamserver.world;

import ca.spottedleaf.moonrise.patches.starlight.light.StarLightLightingProvider;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntConsumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import org.jspecify.annotations.Nullable;

/** What the chunk commands read and change. Server thread only; nothing here loads or generates a chunk. */
public final class ChunkTools {

    private ChunkTools() {
    }

    public record Info(boolean loaded, String state, boolean slime, String biome, long inhabitedTicks, boolean kept, List<String> structures,
                       int entityCount, Map<String, Integer> entities, int blockEntityCount, Map<String, Integer> blockEntities) {
    }

    public record Full(ServerLevel level, ChunkPos pos, int entities, int blockEntities, String most, int y) {
    }

    public enum Kind {
        ITEMS, XP, MONSTERS, ANIMALS, ALL;

        public static @Nullable Kind of(final String name) {
            for (final Kind kind : values()) if (kind.name().equalsIgnoreCase(name)) return kind;
            return null;
        }

        boolean matches(final Entity entity) {
            return switch (this) {
                case ITEMS -> entity instanceof ItemEntity;
                case XP -> entity instanceof ExperienceOrb;
                case MONSTERS -> entity instanceof Enemy;
                case ANIMALS -> entity instanceof Mob && !(entity instanceof Enemy) && !entity.getType().getCategory().getName().equals("misc"); // villagers and golems are "misc"
                case ALL -> entity instanceof Mob || entity instanceof ItemEntity || entity instanceof ExperienceOrb;
            };
        }
    }

    private static @Nullable LevelChunk loaded(final ServerLevel level, final int x, final int z) {
        return level.getChunkSource().getChunkNow(x, z);
    }

    private static List<LevelChunk> loaded(final ServerLevel level, final int x, final int z, final int radius) {
        final List<LevelChunk> out = new ArrayList<>();
        for (int cz = z - radius; cz <= z + radius; cz++) {
            for (int cx = x - radius; cx <= x + radius; cx++) {
                final LevelChunk chunk = loaded(level, cx, cz);
                if (chunk != null) out.add(chunk);
            }
        }
        return out;
    }

    public static Map<String, Integer> count(final Collection<Entity> entities) {
        final Map<String, Integer> counts = new TreeMap<>();
        for (final Entity entity : entities) counts.merge(EntityType.getKey(entity.getType()).getPath(), 1, Integer::sum);
        return sorted(counts);
    }

    private static Map<String, Integer> sorted(final Map<String, Integer> counts) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    private static Map<String, Integer> blockEntities(final LevelChunk chunk) {
        final Map<String, Integer> counts = new TreeMap<>();
        for (final BlockEntity blockEntity : chunk.getBlockEntities().values()) {
            final Identifier id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
            counts.merge(id == null ? "?" : id.getPath(), 1, Integer::sum);
        }
        return sorted(counts);
    }

    public static Info info(final ServerLevel level, final int x, final int z) {
        final boolean slime = level.paperConfig().entities.spawning.allChunksAreSlimeChunks || WorldgenRandom.seedSlimeChunk(x, z, level.getSeed(), level.paperConfig().entities.spawning.slimeChunkSeed.or(987234911L)).nextInt(10) == 0;
        final boolean kept = level.getForceLoadedChunks().contains(ChunkPos.pack(x, z));
        final LevelChunk chunk = loaded(level, x, z);
        if (chunk == null) return new Info(false, "not loaded", slime, "", 0, kept, List.of(), 0, Map.of(), 0, Map.of());
        final ChunkPos pos = chunk.getPos();
        final List<Entity> entities = ChunkJobs.entities(level, pos);
        entities.removeIf(entity -> entity instanceof Player);
        final var structures = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        final List<String> names = new ArrayList<>();
        chunk.getAllReferences().forEach((structure, starts) -> {
            final Identifier id = structures.getKey(structure);
            if (!starts.isEmpty() && id != null) names.add(id.getPath());
        });
        final int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getMinBlockX() + 8, pos.getMinBlockZ() + 8);
        final String biome = level.getBiome(new net.minecraft.core.BlockPos(pos.getMinBlockX() + 8, y, pos.getMinBlockZ() + 8)).unwrapKey().map(key -> key.identifier().getPath()).orElse("?");
        return new Info(true, chunk.getFullStatus().name().toLowerCase(Locale.ROOT).replace('_', ' '), slime, biome, chunk.getInhabitedTime(), kept, names,
            entities.size(), count(entities), chunk.getBlockEntities().size(), blockEntities(chunk));
    }

    public static List<Full> fullest(final List<ServerLevel> levels, final int limit) {
        final List<Full> out = new ArrayList<>();
        for (final ServerLevel level : levels) {
            final Map<ChunkPos, List<Entity>> byChunk = new java.util.HashMap<>();
            for (final Entity entity : level.getAllEntities()) if (!(entity instanceof Player)) byChunk.computeIfAbsent(entity.chunkPosition(), k -> new ArrayList<>()).add(entity);
            byChunk.forEach((pos, entities) -> {
                final LevelChunk chunk = loaded(level, pos.x(), pos.z());
                if (chunk == null) return;
                out.add(new Full(level, pos, entities.size(), chunk.getBlockEntities().size(), count(entities).keySet().iterator().next(), level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getMinBlockX() + 8, pos.getMinBlockZ() + 8)));
            });
        }
        out.sort(Comparator.comparingInt((Full full) -> full.entities() + full.blockEntities()).reversed());
        return out.subList(0, Math.min(limit, out.size()));
    }

    /** Loaded chunks only; returns how many. */
    public static int relight(final ServerLevel level, final int x, final int z, final int radius, final IntConsumer done) {
        final List<ChunkPos> chunks = new ArrayList<>();
        for (final LevelChunk chunk : loaded(level, x, z, radius)) chunks.add(chunk.getPos());
        if (chunks.isEmpty()) return 0;
        return ((StarLightLightingProvider) level.getLightEngine()).starlight$serverRelightChunks(chunks, chunk -> { }, count -> level.getServer().execute(() -> done.accept(chunks.size())));
    }

    public static int resend(final ServerLevel level, final int x, final int z, final int radius) {
        int sent = 0;
        for (final LevelChunk chunk : loaded(level, x, z, radius)) if (level.getWorld().refreshChunk(chunk.getPos().x(), chunk.getPos().z())) sent++;
        return sent;
    }

    /** The same list as /forceload; returns how many changed. */
    public static int keep(final ServerLevel level, final int x, final int z, final int radius, final boolean keep) {
        int changed = 0;
        for (int cz = z - radius; cz <= z + radius; cz++) for (int cx = x - radius; cx <= x + radius; cx++) if (level.setChunkForced(cx, cz, keep)) changed++;
        return changed;
    }

    public static List<Entity> find(final ServerLevel level, final int x, final int z, final int radius, final Kind kind) {
        final List<Entity> out = new ArrayList<>();
        for (final Entity entity : level.getAllEntities()) {
            final ChunkPos pos = entity.chunkPosition();
            if (Math.abs(pos.x() - x) > radius || Math.abs(pos.z() - z) > radius || !kind.matches(entity)) continue;
            if (entity.hasCustomName() || entity instanceof final OwnableEntity pet && pet.getOwnerReference() != null || entity.hasExactlyOnePlayerPassenger()) continue;
            out.add(entity);
        }
        return out;
    }
}
