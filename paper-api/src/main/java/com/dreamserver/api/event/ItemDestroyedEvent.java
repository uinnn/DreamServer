package com.dreamserver.api.event;

import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/** An item on the ground is destroyed. Not called when it is picked up, merged or when its time is over. */
@NullMarked
public class ItemDestroyedEvent extends EntityEvent {

    public enum Cause {
        FIRE,
        EXPLOSION,
        VOID,
        /** Cactus, lightning, an anvil and the like. */
        OTHER
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Cause cause;

    public ItemDestroyedEvent(final Entity entity, final Cause cause) {
        super(entity);
        this.cause = cause;
    }

    /** {@return how} */
    public Cause getCause() {
        return this.cause;
    }

    public org.bukkit.entity.Item getItem() {
        return (org.bukkit.entity.Item) this.entity;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
