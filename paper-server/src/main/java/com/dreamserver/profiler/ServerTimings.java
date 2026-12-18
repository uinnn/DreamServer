package com.dreamserver.profiler;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Exact timings measured inside the server while a session records: entities, block entities, chunks (heat map),
 * plugin listeners and tasks, chunk IO, and the tick stages from {@link StageProfiler}. Everything but chunk IO runs
 * on the server thread, so it uses plain maps; chunk IO is synchronized.
 */
final class ServerTimings {

    static final int MAX_TRACKED = 200_000;

    final StageProfiler stages;

    /** Per-world data; worlds are few, so a small identity map. */
    final Map<ServerLevel, WorldTimings> worlds = new IdentityHashMap<>();

    static class Stat {
        long nanos, calls, max;

        void add(final long dt) {
            this.nanos += dt;
            this.calls++;
            if (dt > this.max) this.max = dt;
        }
    }

    static final class EntityStat extends Stat {
        final Object type; // EntityType
        final Stat typeStat;
        final java.util.UUID uuid;
        double x, y, z;

        EntityStat(final Object type, final Stat typeStat, final java.util.UUID uuid) {
            this.type = type;
            this.typeStat = typeStat;
            this.uuid = uuid;
        }
    }

    static final class BlockStat extends Stat {
        final Object type; // BlockEntityType
        final Stat typeStat;

        BlockStat(final Object type, final Stat typeStat) {
            this.type = type;
            this.typeStat = typeStat;
        }
    }

    static final class ChunkStat {
        long entityNanos, blockNanos, entityTicks, blockTicks;
    }

    static final class WorldTimings {
        final Map<Object, Stat> entityTypes = new IdentityHashMap<>(); // EntityType -> stat
        final Int2ObjectOpenHashMap<EntityStat> entities = new Int2ObjectOpenHashMap<>();
        final Map<Object, Stat> blockTypes = new IdentityHashMap<>(); // BlockEntityType -> stat
        final Long2ObjectOpenHashMap<BlockStat> blocks = new Long2ObjectOpenHashMap<>();
    }

    static final class ListenerStat extends Stat {
        final String plugin, event, listener, priority;

        ListenerStat(final String plugin, final String event, final String listener, final String priority) {
            this.plugin = plugin;
            this.event = event;
            this.listener = listener;
            this.priority = priority;
        }
    }

    static final class TaskStat extends Stat {
        final String plugin, task;

        TaskStat(final String plugin, final String task) {
            this.plugin = plugin;
            this.task = task;
        }
    }

    // keyed by (listener object, event class): one listener object can handle several events
    final Map<Object, Map<Class<?>, ListenerStat>> listeners = new IdentityHashMap<>();
    final Map<Object, TaskStat> tasks = new IdentityHashMap<>();
    final Map<String, Stat> chunkIo = new java.util.LinkedHashMap<>();

    /** Exact timings are taken on one tick in {@link #every}; chunk IO (other threads) is always timed. */
    final int every;
    final Thread mainThread = Thread.currentThread();
    boolean sampleThisTick;
    long sampledTicks;
    private long tickCounter;

    ServerTimings(final int stageDepth, final int every) {
        this.stages = new StageProfiler(stageDepth);
        this.every = Math.max(1, every);
    }

    private boolean stagesOpen;

    /**
     * Profiler scope opened by the tick loop (also opened when the loop runs without ticking): attaches the stage
     * profiler while the current tick is a measured one.
     */
    boolean attachStages() {
        if (!this.sampleThisTick) return false;
        if (!this.stagesOpen) {
            this.stages.open();
            this.stagesOpen = true;
        }
        return true;
    }

    /** End of a real server tick: closes its measurement and decides whether the next tick is measured. */
    void endTick() {
        if (this.sampleThisTick) {
            if (this.stagesOpen) this.stages.close();
            this.stagesOpen = false;
            this.sampledTicks++;
        }
        this.sampleThisTick = ++this.tickCounter % this.every == 0;
    }

    private @org.jspecify.annotations.Nullable ServerLevel lastLevel;
    private @org.jspecify.annotations.Nullable WorldTimings lastWorld;

    private WorldTimings world(final ServerLevel level) {
        if (level == this.lastLevel) return this.lastWorld;
        WorldTimings w = this.worlds.get(level);
        if (w == null) {
            w = new WorldTimings();
            this.worlds.put(level, w);
        }
        this.lastLevel = level;
        this.lastWorld = w;
        return w;
    }

    private static long chunkKey(final int blockX, final int blockZ) {
        return ((long) (blockZ >> 4) << 32) | ((blockX >> 4) & 0xFFFFFFFFL);
    }

    /** Hot path: one hash lookup per entity tick (type stat and chunk come from the entity's own record). */
    void entity(final Entity entity, final long dt) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        final WorldTimings w = this.world(level);
        EntityStat stat = w.entities.get(entity.getId());
        if (stat == null) {
            final Object type = entity.getType();
            Stat typeStat = w.entityTypes.get(type);
            if (typeStat == null) w.entityTypes.put(type, typeStat = new Stat());
            if (w.entities.size() >= MAX_TRACKED) {
                typeStat.add(dt);
                return;
            }
            w.entities.put(entity.getId(), stat = new EntityStat(type, typeStat, entity.getUUID()));
        }
        stat.add(dt);
        stat.typeStat.add(dt);
        stat.x = entity.getX();
        stat.y = entity.getY();
        stat.z = entity.getZ();
    }

    void blockEntity(final BlockEntity blockEntity, final long dt) {
        if (!(blockEntity.getLevel() instanceof ServerLevel level)) return;
        final WorldTimings w = this.world(level);
        final long posKey = blockEntity.getBlockPos().asLong();
        BlockStat stat = w.blocks.get(posKey);
        if (stat == null) {
            final Object type = blockEntity.getType();
            Stat typeStat = w.blockTypes.get(type);
            if (typeStat == null) w.blockTypes.put(type, typeStat = new Stat());
            if (w.blocks.size() >= MAX_TRACKED) {
                typeStat.add(dt);
                return;
            }
            w.blocks.put(posKey, stat = new BlockStat(type, typeStat));
        }
        stat.add(dt);
        stat.typeStat.add(dt);
    }

    /** Heat map: entity time goes to the chunk the entity was last seen in, block entity time to its chunk. */
    static Long2ObjectOpenHashMap<ChunkStat> chunks(final WorldTimings w) {
        final Long2ObjectOpenHashMap<ChunkStat> out = new Long2ObjectOpenHashMap<>();
        for (final EntityStat e : w.entities.values()) {
            final ChunkStat c = out.computeIfAbsent(chunkKey((int) Math.floor(e.x), (int) Math.floor(e.z)), k -> new ChunkStat());
            c.entityNanos += e.nanos;
            c.entityTicks += e.calls;
        }
        for (final Long2ObjectMap.Entry<BlockStat> e : w.blocks.long2ObjectEntrySet()) {
            final net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(e.getLongKey());
            final ChunkStat c = out.computeIfAbsent(chunkKey(pos.getX(), pos.getZ()), k -> new ChunkStat());
            c.blockNanos += e.getValue().nanos;
            c.blockTicks += e.getValue().calls;
        }
        return out;
    }

    void listener(final org.bukkit.plugin.RegisteredListener registration, final org.bukkit.event.Event event, final long dt) {
        final Map<Class<?>, ListenerStat> byEvent = this.listeners.computeIfAbsent(registration, k -> new IdentityHashMap<>(4));
        ListenerStat stat = byEvent.get(event.getClass());
        if (stat == null) {
            byEvent.put(event.getClass(), stat = new ListenerStat(registration.getPlugin().getName(), event.getEventName(),
                registration.getListener().getClass().getName(), registration.getPriority().name()));
        }
        stat.add(dt);
    }

    void task(final org.bukkit.plugin.Plugin owner, final Object task, final String taskClass, final long dt) {
        TaskStat stat = this.tasks.get(task);
        if (stat == null) this.tasks.put(task, stat = new TaskStat(owner == null ? "?" : owner.getName(), taskClass));
        stat.add(dt);
    }

    synchronized void chunkIo(final String kind, final long dt) {
        Stat stat = this.chunkIo.get(kind);
        if (stat == null) this.chunkIo.put(kind, stat = new Stat());
        stat.add(dt);
    }

    static String typeName(final Object type) {
        if (type instanceof net.minecraft.world.entity.EntityType<?> e) return net.minecraft.world.entity.EntityType.getKey(e).toString();
        if (type instanceof net.minecraft.world.level.block.entity.BlockEntityType<?> b) {
            final net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(b);
            return id == null ? "?" : id.toString();
        }
        return String.valueOf(type);
    }
}
