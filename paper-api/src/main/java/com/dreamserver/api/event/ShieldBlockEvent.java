package com.dreamserver.api.event;

import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/** A shield, or another item that blocks, stopped damage. */
@NullMarked
public class ShieldBlockEvent extends EntityEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final DamageSource source;
    private final double blocked;
    private final ItemStack shield;

    public ShieldBlockEvent(final Entity entity, final DamageSource source, final double blocked, final ItemStack shield) {
        super(entity);
        this.source = source;
        this.blocked = blocked;
        this.shield = shield;
    }

    /** {@return where the damage came from} */
    public DamageSource getSource() {
        return this.source;
    }

    /** {@return how much was stopped} */
    public double getBlocked() {
        return this.blocked;
    }

    /** {@return the item that blocked} */
    public ItemStack getShield() {
        return this.shield.clone();
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
