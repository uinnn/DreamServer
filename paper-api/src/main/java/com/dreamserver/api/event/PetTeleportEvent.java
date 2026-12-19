package com.dreamserver.api.event;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/** An animal is about to teleport to its owner. */
@NullMarked
public class PetTeleportEvent extends EntityEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Location from;
    private final Location to;
    private final UUID ownerId;
    private boolean cancelled;

    public PetTeleportEvent(final Entity entity, final Location from, final Location to, final UUID ownerId) {
        super(entity);
        this.from = from;
        this.to = to;
        this.ownerId = ownerId;
    }

    /** {@return where it is} */
    public Location getFrom() {
        return this.from.clone();
    }

    /** {@return where it goes} */
    public Location getTo() {
        return this.to.clone();
    }

    /** {@return the owner} */
    public UUID getOwnerId() {
        return this.ownerId;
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
