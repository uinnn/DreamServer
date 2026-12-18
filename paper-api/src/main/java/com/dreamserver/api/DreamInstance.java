package com.dreamserver.api;

import java.util.concurrent.CompletableFuture;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;

/** A world made from a model that lives only in memory. It is gone when it is removed or the server stops. */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface DreamInstance {

    String name();

    String model();

    World world();

    /** {@return whether the world still exists} */
    boolean exists();

    /** Takes the player there and remembers where they came from. */
    void visit(Player player);

    /** Brings the world back to the model. Gives how many blocks changed. */
    CompletableFuture<Integer> reset();

    /** Saves the world as it is now as a new model on disk. */
    CompletableFuture<Void> save(String newModel);

    /** Removes the world by itself after being empty for so many seconds; 0 to keep it. */
    void expire(int seconds);

    /** Removes the world. Players inside go back to where they came from. False when a plugin does not let it go. */
    boolean remove();
}
