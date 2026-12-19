package com.dreamserver.api.data;

import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockEvent;
import org.jspecify.annotations.NullMarked;

/**
 * A block with data is gone, whatever the reason: broken, blown up, burnt, replaced by a command. Called at the start of the next
 * tick, so the block here is already the new one. During the events that come before, such as {@code BlockBreakEvent}, the data
 * can still be read from the block.
 */
@NullMarked
public class BlockDataLostEvent extends BlockEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final BlockData oldBlock;
    private final PersistentDataContainerView data;

    public BlockDataLostEvent(final Block block, final BlockData oldBlock, final PersistentDataContainerView data) {
        super(block);
        this.oldBlock = oldBlock;
        this.data = data;
    }

    /** {@return the block that had the data} */
    public BlockData getOldBlock() {
        return this.oldBlock;
    }

    /** {@return what it had} */
    public PersistentDataContainerView getData() {
        return this.data;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
