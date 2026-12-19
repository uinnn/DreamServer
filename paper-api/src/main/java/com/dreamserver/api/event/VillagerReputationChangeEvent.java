package com.dreamserver.api.event;

import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/**
 * What a villager thinks of a player changed because of something that happened. Slow forgetting does not call it.
 */
@NullMarked
public class VillagerReputationChangeEvent extends EntityEvent {

    public enum Reason {
        CURED,
        TRADE,
        HURT,
        /** Another villager was killed. */
        KILLED,
        OTHER
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID playerId;
    private final int from;
    private final int to;
    private final Reason reason;

    public VillagerReputationChangeEvent(final Entity entity, final UUID playerId, final int from, final int to, final Reason reason) {
        super(entity);
        this.playerId = playerId;
        this.from = from;
        this.to = to;
        this.reason = reason;
    }

    /** {@return the player} */
    public UUID getPlayerId() {
        return this.playerId;
    }

    /** {@return the reputation before} */
    public int getFrom() {
        return this.from;
    }

    /** {@return the reputation now} */
    public int getTo() {
        return this.to;
    }

    /** {@return what happened} */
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
