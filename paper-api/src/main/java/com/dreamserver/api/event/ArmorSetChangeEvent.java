package com.dreamserver.api.event;

import net.kyori.adventure.key.Key;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** A player completed a whole set of armor, took one apart, or changed from one to another. */
@NullMarked
public class ArmorSetChangeEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Key from;
    private final @Nullable Key to;

    public ArmorSetChangeEvent(final Player player, final @Nullable Key from, final @Nullable Key to) {
        super(player);
        this.from = from;
        this.to = to;
    }

    /** {@return the set before, such as {@code minecraft:diamond}, or null} */
    public @Nullable Key getFrom() {
        return this.from;
    }

    /** {@return the set now, or null when the four pieces do not match} */
    public @Nullable Key getTo() {
        return this.to;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
