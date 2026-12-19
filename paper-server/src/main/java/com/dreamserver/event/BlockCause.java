package com.dreamserver.event;

import com.dreamserver.api.event.BlockChange;
import com.dreamserver.api.event.BlocksChangedEvent;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.jspecify.annotations.Nullable;

/**
 * Who is changing blocks right now, for {@link BlocksChangedEvent}. The game says what it is about to do with {@link #push} and
 * takes it back with {@link #pop}. While no plugin listens, both do nothing. Server thread only.
 */
public final class BlockCause {

    /** Changes that are told about in another way. */
    private static final BlockCause SILENT = new BlockCause(BlockChange.Cause.OTHER, null);
    private static final BlockCause UNKNOWN = new BlockCause(BlockChange.Cause.OTHER, null);

    private final BlockChange.Cause cause;
    private final @Nullable Entity actor;

    private BlockCause(final BlockChange.Cause cause, final @Nullable Entity actor) {
        this.cause = cause;
        this.actor = actor;
    }

    private static boolean listening; // looked at once per tick
    private static BlockCause now = UNKNOWN;
    private static Map<ServerLevel, List<BlockChange>> changes = new IdentityHashMap<>();

    public static @Nullable BlockCause push(final BlockChange.Cause cause, final @Nullable Entity actor) {
        if (!listening) return null;
        final BlockCause before = now;
        now = new BlockCause(cause, actor);
        return before;
    }

    /** A plugin did it, perhaps while a player does something: the player stays the one behind it. */
    public static @Nullable BlockCause pushPlugin() {
        return listening && now != SILENT ? push(BlockChange.Cause.PLUGIN, now.actor) : null;
    }

    public static @Nullable BlockCause pushSilent() {
        if (!listening) return null;
        final BlockCause before = now;
        now = SILENT;
        return before;
    }

    public static @Nullable BlockCause pushScheduled(final Block block) {
        return listening ? push(block instanceof BaseFireBlock ? BlockChange.Cause.FIRE : block instanceof FallingBlock ? BlockChange.Cause.GRAVITY : BlockChange.Cause.OTHER, null) : null;
    }

    public static void pop(final @Nullable BlockCause before) {
        if (before != null) now = before;
    }

    /** From every block change of every world. */
    public static void changed(final LevelChunk chunk, final BlockPos pos, final BlockState old, final BlockState state) {
        if (!listening || now == SILENT || !(chunk.getLevel() instanceof final ServerLevel level)) return;
        final boolean piston = old.is(Blocks.MOVING_PISTON) || state.is(Blocks.MOVING_PISTON);
        changes.computeIfAbsent(level, k -> new ArrayList<>()).add(new BlockChange(CraftBlock.at(level, pos.immutable()), old.asBlockData(), state.asBlockData(), piston ? BlockChange.Cause.PISTON : now.cause, now.actor == null ? null : now.actor.getBukkitEntity()));
    }

    static void tick() {
        listening = Events.on(BlocksChangedEvent.getHandlerList());
        now = UNKNOWN; // also after something went wrong in between
        if (changes.isEmpty()) return;
        final Map<ServerLevel, List<BlockChange>> done = changes;
        changes = new IdentityHashMap<>();
        done.forEach((level, list) -> org.bukkit.Bukkit.getPluginManager().callEvent(new BlocksChangedEvent(level.getWorld(), java.util.Collections.unmodifiableList(list))));
    }
}
