package com.dreamserver.api;

import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** A place in a world that can go back to a saved model. */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface DreamArea {

    String name();

    /** {@return the model with its changes, such as {@code arena rotate:90}} */
    String model();

    /** {@return the world, or null while it is not loaded} */
    @Nullable World world();

    /** {@return the corner with the lowest coordinates, or null while the world is not loaded} */
    @Nullable Location corner();

    /**
     * How much of the area is broken, from 0 to 1. It is counted as blocks change, so asking is cheap.
     * The first call starts the counting and gives -1 until it is ready, about a second later.
     */
    double broken();

    /** Brings the area back. Gives how many blocks changed; fails when a plugin stops it or the model cannot be read. */
    CompletableFuture<Integer> reset();

    /**
     * The same options as {@code /dream model set}, for example {@code set("every", "10m")} or {@code set("fill", "stone=60 coal_ore=40")}.
     *
     * @throws IllegalArgumentException when the option or the value is wrong
     */
    void set(String option, String value);

    /** Stops following the area. The blocks stay as they are. */
    void forget();
}
