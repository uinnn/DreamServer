package com.dreamserver.api.event;

import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/**
 * An arrow or another projectile is gone without having hit anything, for example because it fell out of the world.
 */
@NullMarked
public class ProjectileExpiredEvent extends EntityEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public ProjectileExpiredEvent(final Entity entity) {
        super(entity);
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
