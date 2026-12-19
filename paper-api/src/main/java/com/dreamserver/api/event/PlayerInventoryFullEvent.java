package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/** The last empty slot of a player got filled. */
@NullMarked
public class PlayerInventoryFullEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public PlayerInventoryFullEvent(final Player player) {
        super(player);
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
