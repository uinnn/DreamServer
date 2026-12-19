package com.dreamserver.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.NullMarked;

/** The server keeps up again, for at least two seconds. */
@NullMarked
public class ServerLagEndEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final double seconds;
    private final double worst;

    public ServerLagEndEvent(final double seconds, final double worst) {
        this.seconds = seconds;
        this.worst = worst;
    }

    /** {@return how long it lasted} */
    public double getSeconds() {
        return this.seconds;
    }

    /** {@return the longest tick, in milliseconds} */
    public double getWorst() {
        return this.worst;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
