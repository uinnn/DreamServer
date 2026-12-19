package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/**
 * The connection of a player became clearly better or worse. A ping that jumps around one limit does not call it again
 * and again.
 */
@NullMarked
public class PlayerConnectionQualityEvent extends PlayerEvent {

    /** Up to about 120 ms, up to about 250 ms, and above. */
    public enum Quality {
        GOOD,
        FAIR,
        POOR
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Quality from;
    private final Quality to;
    private final int ping;

    public PlayerConnectionQualityEvent(final Player player, final Quality from, final Quality to, final int ping) {
        super(player);
        this.from = from;
        this.to = to;
        this.ping = ping;
    }

    /** {@return how it was} */
    public Quality getFrom() {
        return this.from;
    }

    /** {@return how it is} */
    public Quality getTo() {
        return this.to;
    }

    /** {@return the ping now, in milliseconds} */
    public int getPing() {
        return this.ping;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
