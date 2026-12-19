package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/** A player is no longer fighting. How long it takes without a hit is the setting {@code combat.seconds}. */
@NullMarked
public class PlayerCombatLeaveEvent extends PlayerEvent {

    public enum Reason {
        TIME,
        DEATH,
        QUIT
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Reason reason;

    public PlayerCombatLeaveEvent(final Player player, final Reason reason) {
        super(player);
        this.reason = reason;
    }

    /** {@return how the fight ended} */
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
