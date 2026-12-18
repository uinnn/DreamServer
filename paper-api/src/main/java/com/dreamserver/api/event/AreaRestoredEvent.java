package com.dreamserver.api.event;

import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.NullMarked;

/** An area (or a world made from a model) is back to how it was saved. */
@NullMarked
public class AreaRestoredEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String name;
    private final World world;
    private final AreaResetEvent.Cause cause;
    private final int blocks;

    public AreaRestoredEvent(final String name, final World world, final AreaResetEvent.Cause cause, final int blocks) {
        this.name = name;
        this.world = world;
        this.cause = cause;
        this.blocks = blocks;
    }

    /** {@return the name of the area, or of the world made from a model} */
    public String getName() {
        return this.name;
    }

    public World getWorld() {
        return this.world;
    }

    public AreaResetEvent.Cause getCause() {
        return this.cause;
    }

    /** {@return how many blocks were changed} */
    public int getBlocks() {
        return this.blocks;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
