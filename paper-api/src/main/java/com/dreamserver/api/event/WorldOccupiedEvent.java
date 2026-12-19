package com.dreamserver.api.event;

import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.WorldEvent;
import org.jspecify.annotations.NullMarked;

/** A player came into a world without players. */
@NullMarked
public class WorldOccupiedEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;

    public WorldOccupiedEvent(final World world, final Player player) {
        super(world);
        this.player = player;
    }

    /** {@return who came} */
    public Player getPlayer() {
        return this.player;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
