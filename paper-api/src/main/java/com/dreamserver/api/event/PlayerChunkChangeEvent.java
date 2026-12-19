package com.dreamserver.api.event;

import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/** A player is in another chunk, also after a teleport or in another world. Called at most once per tick. */
@NullMarked
public class PlayerChunkChangeEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Chunk from;
    private final Chunk to;

    public PlayerChunkChangeEvent(final Player player, final Chunk from, final Chunk to) {
        super(player);
        this.from = from;
        this.to = to;
    }

    /** {@return the chunk before} */
    public Chunk getFrom() {
        return this.from;
    }

    /** {@return the chunk now} */
    public Chunk getTo() {
        return this.to;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
