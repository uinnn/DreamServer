package com.dreamserver.api;

import com.dreamserver.api.data.DreamBlock;
import io.papermc.paper.persistence.PersistentDataKey;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * What DreamServer offers to plugins. Check {@link #available()} first when the plugin also runs on Paper.
 * Everything is called from the main thread, and futures complete there.
 */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface Dream {

    /** {@return whether this is a DreamServer} On Paper this class does not exist, so look for it with {@code Class.forName}. */
    static boolean available() {
        return Holder.dream != null;
    }

    static Dream get() {
        final Dream dream = Holder.dream;
        if (dream == null) throw new IllegalStateException("the server has not started yet");
        return dream;
    }

    /** {@return the names of the saved models} */
    List<String> models();

    /** Saves a box of blocks as a new model. */
    CompletableFuture<Void> saveModel(String name, World world, BoundingBox box, boolean entities);

    Collection<DreamArea> areas();

    @Nullable DreamArea area(String name);

    /**
     * Puts a model in a world and follows it as an area.
     *
     * @param model the name of a model, also with changes: {@code arena rotate:90 theme:oak=spruce}
     * @param corner where the corner with the lowest coordinates goes
     */
    CompletableFuture<DreamArea> placeArea(String name, String model, Location corner);

    Collection<DreamInstance> instances();

    @Nullable DreamInstance instance(String name);

    /**
     * Makes a world in memory from a model.
     *
     * @param model the name of a model, also with changes
     */
    CompletableFuture<DreamInstance> createInstance(String name, String model);

    /** Use {@link DreamBlock#of(org.bukkit.block.Block)}. */
    @ApiStatus.Internal
    DreamBlock blockData(Block block);

    @ApiStatus.Internal
    List<DreamBlock> blocksWithData(Chunk chunk, PersistentDataKey<?> key);

    @ApiStatus.Internal
    List<DreamBlock> blocksWithData(World world, PersistentDataKey<?> key);

    @ApiStatus.Internal
    List<DreamBlock> blocksWithData(Location center, double distance, PersistentDataKey<?> key);

    /** Not for plugins. */
    @ApiStatus.Internal
    final class Holder {
        private static volatile @Nullable Dream dream;

        private Holder() {
        }

        public static void set(final Dream implementation) {
            if (dream != null) throw new UnsupportedOperationException("already set");
            dream = implementation;
        }
    }
}
