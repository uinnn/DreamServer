package com.dreamserver.api.event;

import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.WorldEvent;
import org.jspecify.annotations.NullMarked;

/** A world in memory was made from a model and is ready. */
@NullMarked
public class InstanceCreateEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String name;
    private final String model;

    public InstanceCreateEvent(final World world, final String name, final String model) {
        super(world);
        this.name = name;
        this.model = model;
    }

    /** {@return its name} */
    public String getName() {
        return this.name;
    }

    /** {@return the model it was made from} */
    public String getModel() {
        return this.model;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
