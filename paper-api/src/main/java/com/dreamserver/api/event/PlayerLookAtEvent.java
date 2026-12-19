package com.dreamserver.api.event;

import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A player begins to look at another block or entity within reach. Looked at every second tick, only while a plugin
 * listens.
 */
@NullMarked
public class PlayerLookAtEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Block block;
    private final @Nullable Entity target;

    public PlayerLookAtEvent(final Player player, final @Nullable Block block, final @Nullable Entity target) {
        super(player);
        this.block = block;
        this.target = target;
    }

    /** {@return the block, or null when it is an entity or nothing} */
    public @Nullable Block getBlock() {
        return this.block;
    }

    /** {@return the entity, or null when it is a block or nothing} */
    public @Nullable Entity getTarget() {
        return this.target;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
