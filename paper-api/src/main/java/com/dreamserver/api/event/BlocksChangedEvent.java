package com.dreamserver.api.event;

import java.util.List;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.WorldEvent;
import org.jspecify.annotations.NullMarked;

/**
 * Blocks of a world changed, for whatever reason. Called once per tick with all of them, at the start of the next
 * tick, because there can be thousands. The resets of areas are left out: {@link AreaRestoredEvent} tells about them.
 */
@NullMarked
public class BlocksChangedEvent extends WorldEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final List<BlockChange> changes;

    public BlocksChangedEvent(final World world, final List<BlockChange> changes) {
        super(world);
        this.changes = changes;
    }

    /** {@return the changes in their order; one block can be there more than once} */
    public List<BlockChange> getChanges() {
        return this.changes;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
