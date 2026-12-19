package com.dreamserver.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.NullMarked;

/** The server no longer keeps up: over a second, ticks take more than 50 ms on average. */
@NullMarked
public class ServerLagStartEvent extends Event {

    public enum Cause {
        /** Java stopped the server to clean its memory. */
        MEMORY,
        /** One very long tick. */
        SPIKE,
        /** Every tick has too much to do. */
        LOAD
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final double mspt;
    private final Cause cause;

    public ServerLagStartEvent(final double mspt, final Cause cause) {
        this.mspt = mspt;
        this.cause = cause;
    }

    /** {@return the average time of a tick over the last second, in milliseconds} */
    public double getMspt() {
        return this.mspt;
    }

    /** {@return what it looks like; for the real reason, record with the profiler} */
    public Cause getCause() {
        return this.cause;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
