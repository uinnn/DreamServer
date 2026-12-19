package com.dreamserver.api.event;

import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/**
 * A player broke a block. {@code BlockBreakEvent} comes before and can still be cancelled; here the block is gone and
 * the items are on the ground.
 */
@NullMarked
public class BlockBrokenEvent extends BlockEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final BlockData oldBlock;
    private final ItemStack tool;
    private final List<Item> drops;

    public BlockBrokenEvent(final Block block, final Player player, final BlockData oldBlock, final ItemStack tool, final List<Item> drops) {
        super(block);
        this.player = player;
        this.oldBlock = oldBlock;
        this.tool = tool;
        this.drops = drops;
    }

    /** {@return who broke it} */
    public Player getPlayer() {
        return this.player;
    }

    /** {@return what it was} */
    public BlockData getOldBlock() {
        return this.oldBlock;
    }

    /** {@return what it was broken with} */
    public ItemStack getTool() {
        return this.tool.clone();
    }

    /** {@return the items that fell} */
    public List<Item> getDrops() {
        return this.drops;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
