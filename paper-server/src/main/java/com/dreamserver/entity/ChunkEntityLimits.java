package com.dreamserver.entity;

import com.dreamserver.template.WorldSettings;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.jspecify.annotations.Nullable;

/**
 * Anti-lag caps on how many items, experience orbs and mobs a single chunk may hold.
 * Entities spawned by commands or plugins (COMMAND, CUSTOM) are never blocked. -1 disables a cap.
 */
public final class ChunkEntityLimits {

    private ChunkEntityLimits() {
    }

    public static boolean allow(final ServerLevel level, final Entity entity, final @Nullable SpawnReason reason) {
        final WorldSettings s = level.dreamSettings;
        if (s.itemsPerChunk < 0 && s.mobsPerChunk < 0 && s.xpOrbsPerChunk < 0) {
            return true;
        }
        if (reason == SpawnReason.COMMAND || reason == SpawnReason.CUSTOM) {
            return true;
        }
        if (entity instanceof ItemEntity && s.itemsPerChunk >= 0) {
            return below(level, entity, ItemEntity.class, s.itemsPerChunk);
        }
        if (entity instanceof ExperienceOrb && s.xpOrbsPerChunk >= 0) {
            return below(level, entity, ExperienceOrb.class, s.xpOrbsPerChunk);
        }
        if (entity instanceof Mob && s.mobsPerChunk >= 0) {
            return below(level, entity, Mob.class, s.mobsPerChunk);
        }
        return true;
    }

    private static <T extends Entity> boolean below(final ServerLevel level, final Entity entity, final Class<T> type, final int limit) {
        if (limit == 0) {
            return false;
        }
        final int chunkX = entity.getBlockX() >> 4;
        final int chunkZ = entity.getBlockZ() >> 4;
        final AABB box = new AABB(chunkX << 4, level.getMinY(), chunkZ << 4, (chunkX << 4) + 16, level.getMaxY() + 1, (chunkZ << 4) + 16);
        final List<T> found = new ArrayList<>(Math.min(limit, 64));
        level.getEntities(EntityTypeTest.forClass(type), box, e -> true, found, limit);
        return found.size() < limit;
    }
}
