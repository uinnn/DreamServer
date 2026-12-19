package com.dreamserver.api.event;

import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/** The health of a living entity changed, for whatever reason. */
@NullMarked
public class EntityHealthChangeEvent extends EntityEvent {

    public enum Reason {
        DAMAGE,
        HEAL,
        /** A plugin, a command or something else that sets it directly. */
        OTHER
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final double from;
    private final double to;
    private final Reason reason;

    public EntityHealthChangeEvent(final Entity entity, final double from, final double to, final Reason reason) {
        super(entity);
        this.from = from;
        this.to = to;
        this.reason = reason;
    }

    /** {@return the health before} */
    public double getFrom() {
        return this.from;
    }

    /** {@return the health now} */
    public double getTo() {
        return this.to;
    }

    /** {@return why} */
    public Reason getReason() {
        return this.reason;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
