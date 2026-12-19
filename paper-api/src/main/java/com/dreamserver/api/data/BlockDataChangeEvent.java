package com.dreamserver.api.data;

import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** A plugin saved, changed or removed data of a block, see {@link DreamBlock}. When the block itself is gone, {@link BlockDataLostEvent} is called instead. */
@NullMarked
public class BlockDataChangeEvent extends BlockEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable NamespacedKey key;
    private final boolean place;

    public BlockDataChangeEvent(final Block block, final @Nullable NamespacedKey key, final boolean place) {
        super(block);
        this.key = key;
        this.place = place;
    }

    /** {@return what changed, or null when everything was removed at once} */
    public @Nullable NamespacedKey getKey() {
        return this.key;
    }

    /** {@return whether it is data of the place and not of the block, see {@link DreamBlock#place()}} */
    public boolean isPlace() {
        return this.place;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
