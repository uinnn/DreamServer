package com.dreamserver.api.event;

import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/**
 * A player closed a chest or another container after putting in or taking out something. Only what this player did
 * counts, also when others use it at the same time.
 */
@NullMarked
public class ContainerChangeEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Inventory inventory;
    private final List<ItemStack> added;
    private final List<ItemStack> taken;

    public ContainerChangeEvent(final Player player, final Inventory inventory, final List<ItemStack> added, final List<ItemStack> taken) {
        super(player);
        this.inventory = inventory;
        this.added = added;
        this.taken = taken;
    }

    /** {@return the container} */
    public Inventory getInventory() {
        return this.inventory;
    }

    /** {@return what the player put in} */
    public List<ItemStack> getAdded() {
        return this.added;
    }

    /** {@return what the player took out} */
    public List<ItemStack> getTaken() {
        return this.taken;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
