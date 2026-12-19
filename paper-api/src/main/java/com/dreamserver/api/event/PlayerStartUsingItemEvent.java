package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/** A player begins to eat, drink, aim, block or use an item in another way that takes time. */
@NullMarked
public class PlayerStartUsingItemEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final ItemStack item;
    private final EquipmentSlot hand;
    private boolean cancelled;

    public PlayerStartUsingItemEvent(final Player player, final ItemStack item, final EquipmentSlot hand) {
        super(player);
        this.item = item;
        this.hand = hand;
    }

    /** {@return the item} */
    public ItemStack getItem() {
        return this.item.clone();
    }

    /** {@return the hand it is in} */
    public EquipmentSlot getHand() {
        return this.hand;
    }

    @Override
    public boolean isCancelled() {
        return this.cancelled;
    }

    @Override
    public void setCancelled(final boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
