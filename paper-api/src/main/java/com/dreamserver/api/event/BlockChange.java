package com.dreamserver.api.event;

import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * One block that changed, see {@link BlocksChangedEvent}.
 *
 * @param block where; it may already be something else again
 * @param from what it was
 * @param to what it became
 * @param cause why
 * @param actor who did it, as far as the server knows: the player, the mob, who lit the TNT
 */
@NullMarked
public record BlockChange(Block block, BlockData from, BlockData to, Cause cause, @Nullable Entity actor) {

    public enum Cause {
        /** Broken, placed or used by a player. */
        PLAYER,
        EXPLOSION,
        PISTON,
        /** Water and lava flow. */
        FLUID,
        FIRE,
        /** Plants grow, leaves decay, ice melts, copper gets old. */
        NATURE,
        /** Sand and the like begin to fall. */
        GRAVITY,
        /** An enderman, a sheep, a falling block that lands. */
        ENTITY,
        COMMAND,
        PLUGIN,
        /** Redstone, scheduled changes and everything else. */
        OTHER
    }
}
