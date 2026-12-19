package com.dreamserver.api.event;

import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/** A player is in another biome, also after a teleport. */
@NullMarked
public class PlayerBiomeChangeEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Biome from;
    private final Biome to;

    public PlayerBiomeChangeEvent(final Player player, final Biome from, final Biome to) {
        super(player);
        this.from = from;
        this.to = to;
    }

    /** {@return the biome before} */
    public Biome getFrom() {
        return this.from;
    }

    /** {@return the biome now} */
    public Biome getTo() {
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
