package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/**
 * A player has more of an item than in the tick before, wherever it came from. Moving items inside the inventory does
 * not count, and neither does wear.
 */
@NullMarked
public class PlayerItemGainEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final ItemStack item;
    private final ItemCause cause;

    public PlayerItemGainEvent(final Player player, final ItemStack item, final ItemCause cause) {
        super(player);
        this.item = item;
        this.cause = cause;
    }

    /** {@return the item, with how many came} */
    public ItemStack getItem() {
        return this.item.clone();
    }

    /** {@return where it most likely came from} */
    public ItemCause getCause() {
        return this.cause;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
