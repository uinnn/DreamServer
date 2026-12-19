package com.dreamserver.api.event;

import org.bukkit.World;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.NullMarked;

/** An area (or a world made from a model) is about to go back to how it was saved. Cancel it to leave it as it is. */
@NullMarked
public class AreaResetEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    /** Why it goes back. */
    public enum Cause {
        COMMAND,
        PLUGIN,
        /** The time set for it is over. */
        TIME,
        /** Enough of it is broken. */
        BROKEN,
        /** The last player left. */
        EMPTY
    }

    private final String name;
    private final World world;
    private final Cause cause;
    private boolean cancelled;

    public AreaResetEvent(final String name, final World world, final Cause cause) {
        this.name = name;
        this.world = world;
        this.cause = cause;
    }

    /** {@return the name of the area, or of the world made from a model} */
    public String getName() {
        return this.name;
    }

    public World getWorld() {
        return this.world;
    }

    public Cause getCause() {
        return this.cause;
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
