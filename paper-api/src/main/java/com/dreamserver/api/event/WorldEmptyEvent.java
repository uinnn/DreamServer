package com.dreamserver.api.event;

import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.WorldEvent;
import org.jspecify.annotations.NullMarked;

/** The last player left a world. */
@NullMarked
public class WorldEmptyEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public WorldEmptyEvent(final World world) {
        super(world);
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
