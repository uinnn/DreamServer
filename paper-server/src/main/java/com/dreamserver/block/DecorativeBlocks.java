package com.dreamserver.block;

import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.jspecify.annotations.Nullable;

/**
 * Decorative block entities: same block and same client-side data (rendering is unchanged),
 * but no ticking and no container/menu/comparator behaviour.
 *
 * <p>The mark lives in the block entity's persistent data container under {@code dreamserver:decorative},
 * so it is saved with the chunk, copied by schematic tools, and plugins can set it through
 * {@code TileState#getPersistentDataContainer()}. An item with
 * {@code block_entity_data={id:"...",PublicBukkitValues:{"dreamserver:decorative":1b}}} places a decorative block.</p>
 */
public final class DecorativeBlocks {

    public static final NamespacedKey KEY = new NamespacedKey("dreamserver", "decorative");

    private DecorativeBlocks() {
    }

    public static boolean isDecorative(final @Nullable BlockEntity blockEntity) {
        return blockEntity != null && blockEntity.dreamDecorative;
    }

    public static boolean isDecorative(final Level level, final BlockPos pos) {
        return isDecorative(level.getBlockEntity(pos));
    }

    /** Reads the mark from the persistent data container; called after the block entity loads its data. */
    public static boolean readMark(final BlockEntity blockEntity) {
        return blockEntity.persistentDataContainer.has(KEY);
    }

    /**
     * Marks or unmarks a block entity and refreshes its ticker.
     *
     * @return false when it holds items and {@code force} is false (nothing changed)
     */
    public static boolean setDecorative(final BlockEntity blockEntity, final boolean decorative, final boolean force) {
        if (decorative && !force && blockEntity instanceof Container container && !container.isEmpty()) {
            return false;
        }
        if (decorative) {
            blockEntity.persistentDataContainer.set(KEY, PersistentDataType.BYTE, (byte) 1);
        } else {
            blockEntity.persistentDataContainer.remove(KEY);
        }
        blockEntity.dreamDecorative = decorative;
        final Level level = blockEntity.getLevel();
        if (level != null && !level.isClientSide()) {
            final LevelChunk chunk = level.getChunkAt(blockEntity.getBlockPos());
            chunk.dreamRefreshBlockEntityTicker(blockEntity);
            blockEntity.setChanged();
        }
        return true;
    }
}
