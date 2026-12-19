package com.dreamserver.api.event;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/**
 * A player walks, flies or rides into another block. Called far less often than {@code PlayerMoveEvent}, which comes
 * first. Cancel it to keep the player out. Not called for teleports.
 */
@NullMarked
public class PlayerMoveBlockEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Location from;
    private final Location to;
    private boolean cancelled;

    public PlayerMoveBlockEvent(final Player player, final Location from, final Location to) {
        super(player);
        this.from = from;
        this.to = to;
    }

    /** {@return where the player was} */
    public Location getFrom() {
        return this.from.clone();
    }

    /** {@return where the player goes} */
    public Location getTo() {
        return this.to.clone();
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
