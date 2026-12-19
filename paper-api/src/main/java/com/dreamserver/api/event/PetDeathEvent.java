package com.dreamserver.api.event;

import java.util.UUID;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/** An animal with an owner died. */
@NullMarked
public class PetDeathEvent extends EntityEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID ownerId;
    private final DamageSource source;

    public PetDeathEvent(final Entity entity, final UUID ownerId, final DamageSource source) {
        super(entity);
        this.ownerId = ownerId;
        this.source = source;
    }

    /** {@return the owner, who may be offline} */
    public UUID getOwnerId() {
        return this.ownerId;
    }

    /** {@return what killed it} */
    public DamageSource getSource() {
        return this.source;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
