package com.dreamserver.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/** A player joins this server for the first time. Called right after {@code PlayerJoinEvent}. */
@NullMarked
public class PlayerFirstJoinEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public PlayerFirstJoinEvent(final Player player) {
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
