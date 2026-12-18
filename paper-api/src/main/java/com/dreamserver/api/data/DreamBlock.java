package com.dreamserver.api.data;

import com.dreamserver.api.Dream;
import io.papermc.paper.persistence.PersistentDataKey;
import java.util.List;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;

/**
 * Data on any block, not only on chests and signs.
 *
 * <p>The data belongs to the block: it moves with pistons and falling sand, stays when the block only changes its look (a door
 * opens, a furnace burns, copper gets old, a log is stripped, dirt becomes grass) and is gone when there is another block. Listen
 * to {@link BlockDataLostEvent} to know. For data that stays whatever is there, use {@link #place()}.</p>
 *
 * <p>It is saved inside the chunk, in the way Paper saves chunk data, so a world still opens on Paper. Only from the main thread.
 * Asking about a block that is not loaded loads its chunk.</p>
 *
 * <pre>{@code
 * static final PersistentDataKey<UUID> OWNER = DataTypes.key("myplugin:owner", DataTypes.UUID);
 *
 * DreamBlock.of(block).set(OWNER, player.getUniqueId());
 * UUID owner = DreamBlock.of(block).get(OWNER);
 * }</pre>
 */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface DreamBlock extends DreamData {

    static DreamBlock of(final Block block) {
        return Dream.get().blockData(block);
    }

    static DreamBlock of(final Location location) {
        return of(location.getBlock());
    }

    /** {@return the blocks of a chunk that have this value} */
    static List<DreamBlock> in(final Chunk chunk, final PersistentDataKey<?> key) {
        return Dream.get().blocksWithData(chunk, key);
    }

    /** {@return the blocks of all loaded chunks of a world that have this value} Only chunks with data are looked at. */
    static List<DreamBlock> in(final World world, final PersistentDataKey<?> key) {
        return Dream.get().blocksWithData(world, key);
    }

    /** {@return the blocks with this value up to a distance, nearest first} Only in loaded chunks. */
    static List<DreamBlock> near(final Location center, final double distance, final PersistentDataKey<?> key) {
        return Dream.get().blocksWithData(center, distance, key);
    }

    Block block();

    /** {@return data of this position, which stays when the block changes or is broken, and does not move with pistons} */
    DreamData place();
}
