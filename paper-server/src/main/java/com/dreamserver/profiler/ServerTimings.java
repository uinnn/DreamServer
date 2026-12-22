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
        /** EntityType or BlockEntityType -> {nanos, calls}: what makes the chunk expensive. */
        final Map<Object, long[]> types = new IdentityHashMap<>(4);

        long total() {
            return this.entityNanos + this.blockNanos;
        }

        private void type(final Object type, final Stat stat) {
            final long[] sum = this.types.computeIfAbsent(type, k -> new long[2]);
            sum[0] += stat.nanos;
            sum[1] += stat.calls;
        }
    }

    /** One AI task of one kind of mob: deciding whether to run (check) and running. */
    static final class AiStat {
        final String kind;
        final Class<?> type;
        long checkNanos, checks, runNanos, runs, max;

        AiStat(final String kind, final Class<?> type) {
            this.kind = kind;
            this.type = type;
        }
    }

    static final class WorldTimings {
        final Map<Object, Stat> entityTypes = new IdentityHashMap<>(); // EntityType -> stat
        final Int2ObjectOpenHashMap<EntityStat> entities = new Int2ObjectOpenHashMap<>();
        final Map<Object, Stat> blockTypes = new IdentityHashMap<>(); // BlockEntityType -> stat
        final Long2ObjectOpenHashMap<BlockStat> blocks = new Long2ObjectOpenHashMap<>();
    }

    static final class ListenerStat extends Stat {
        final String plugin, event, listener, priority;
        long cancels, uncancels;

        ListenerStat(final String plugin, final String event, final String listener, final String priority) {
            this.plugin = plugin;
            this.event = event;
            this.listener = listener;
            this.priority = priority;
        }
    }

    static final class TaskStat extends Stat {
        final String plugin, task;
        long cpuNanos; // async tasks: time actually computing, not waiting

        TaskStat(final String plugin, final String task) {
            this.plugin = plugin;
            this.task = task;
        }
    }

    // keyed by (listener object, event class): one listener object can handle several events
    final Map<Object, Map<Class<?>, ListenerStat>> listeners = new IdentityHashMap<>();
    // by plugin and class: one-shot tasks are a new object every time
    final Map<Object, Map<Object, TaskStat>> tasks = new IdentityHashMap<>();
    final Map<Object, Map<Class<?>, ListenerStat>> asyncListeners = new IdentityHashMap<>(); // guarded by itself
    final Map<Object, Map<Object, TaskStat>> asyncTasks = new IdentityHashMap<>(); // guarded by itself
    /** Mob type -> AI task class -> time; measured on every second sampled tick, because it costs the most. */
    final Map<Object, Map<Class<?>, AiStat>> ai = new IdentityHashMap<>();
    final Map<String, Stat> generation = new java.util.LinkedHashMap<>(); // guarded by itself, like newChunks
    final Map<ServerLevel, it.unimi.dsi.fastutil.longs.LongOpenHashSet> newChunks = new IdentityHashMap<>();
    final NetworkStats network = new NetworkStats();
    final EventStats events = new EventStats();
    final CommandStats commands = new CommandStats();
    final ModuleStats modules = new ModuleStats();
    final Map<String, Stat> chunkIo = new java.util.LinkedHashMap<>();

    /** Exact timings are taken on one tick in {@link #every}; chunk IO (other threads) is always timed. */
    final int every;
    final Thread mainThread = Thread.currentThread();
    boolean sampleThisTick;
    long sampledTicks;
    long aiTicks;
    private long tickCounter;
    private int chosen;
    private final java.util.SplittableRandom random = new java.util.SplittableRandom();
    private boolean aiThisTick;
    /** AI tasks of the mob being ticked right now; null when AI is not measured. */
    @org.jspecify.annotations.Nullable Map<Class<?>, AiStat> currentAi;

    ServerTimings(final int stageDepth, final int every) {
        this.stages = new StageProfiler(stageDepth);
        this.every = Math.max(1, every);
    }

    private boolean stagesOpen;

    // plugin sections (listeners and tasks) of this tick that already ended: {start, length} pairs, server thread
    private long[] ended = new long[128];
    private int endedSize;

    /**
     * Own time of a plugin section that ends now: without the sections that ran inside it (a task that fires an event,
     * for example), so that adding sections up never counts the same time twice.
     */
    private long own(final long start, final long dt) {
        long inside = 0;
        while (this.endedSize > 0 && this.ended[this.endedSize - 2] >= start) {
            inside += this.ended[this.endedSize - 1];
            this.endedSize -= 2;
        }
        if (this.endedSize == this.ended.length) this.ended = java.util.Arrays.copyOf(this.ended, this.endedSize * 2);
        this.ended[this.endedSize++] = start;
        this.ended[this.endedSize++] = dt;
        return Math.max(0, dt - inside);
    }

    /** One second passed (server thread). */
    void second() {
        this.network.second();
        this.events.second(this.sampledTicks);
    }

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
            if (this.aiThisTick) this.aiTicks++;
        }
        this.currentAi = null;
        this.endedSize = 0;
        // one tick of every group, at random: a fixed step would always see, or always miss, a task that runs every 20 ticks
        final int place = (int) (this.tickCounter++ % this.every);
        if (place == 0) this.chosen = this.random.nextInt(this.every);
        this.sampleThisTick = place == this.chosen;
        this.aiThisTick = this.sampleThisTick && (this.sampledTicks & 1) == 0;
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

    void beginEntity(final Entity entity) {
        this.currentAi = this.aiThisTick && entity instanceof net.minecraft.world.entity.Mob
            ? this.ai.computeIfAbsent(entity.getType(), k -> new IdentityHashMap<>()) : null;
    }

    void ai(final Map<Class<?>, AiStat> tasks, final String kind, final Class<?> type, final boolean check, final long dt) {
        AiStat stat = tasks.get(type);
        if (stat == null) tasks.put(type, stat = new AiStat(kind, type));
        if (check) {
            stat.checkNanos += dt;
            stat.checks++;
        } else {
            stat.runNanos += dt;
            stat.runs++;
        }
        if (dt > stat.max) stat.max = dt;
    }

    void chunkStep(final ServerLevel level, final net.minecraft.world.level.ChunkPos pos, final String name, final long dt) {
        final String step = name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
        synchronized (this.generation) {
            this.generation.computeIfAbsent(step, k -> new Stat()).add(dt);
            if (step.equals("terrain")) { // the step that creates the terrain
                final var set = this.newChunks.computeIfAbsent(level, k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet());
                if (set.size() < MAX_TRACKED) set.add(((long) pos.z() << 32) | (pos.x() & 0xFFFFFFFFL));
            }
        }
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
            c.type(e.type, e);
        }
        for (final Long2ObjectMap.Entry<BlockStat> e : w.blocks.long2ObjectEntrySet()) {
            final net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(e.getLongKey());
            final ChunkStat c = out.computeIfAbsent(chunkKey(pos.getX(), pos.getZ()), k -> new ChunkStat());
            c.blockNanos += e.getValue().nanos;
            c.blockTicks += e.getValue().calls;
            c.type(e.getValue().type, e.getValue());
        }
        return out;
    }

    void listener(final org.bukkit.plugin.RegisteredListener registration, final org.bukkit.event.Event event, final long start, final long dt, final boolean wasCancelled) {
        if (!event.isAsynchronous()) {
            final long own = this.own(start, dt);
            this.events.plugin(registration.getPlugin(), own);
            listener(this.listeners, registration, event, own, wasCancelled);
            return;
        }
        synchronized (this.asyncListeners) {
            listener(this.asyncListeners, registration, event, dt, wasCancelled);
        }
    }

    private static void listener(final Map<Object, Map<Class<?>, ListenerStat>> map, final org.bukkit.plugin.RegisteredListener registration, final org.bukkit.event.Event event, final long dt, final boolean wasCancelled) {
        final Map<Class<?>, ListenerStat> byEvent = map.computeIfAbsent(registration, k -> new IdentityHashMap<>(4));
        ListenerStat stat = byEvent.get(event.getClass());
        if (stat == null) {
            byEvent.put(event.getClass(), stat = new ListenerStat(registration.getPlugin().getName(), event.getEventName(),
                registration.getListener().getClass().getName(), registration.getPriority().name()));
        }
        stat.add(dt);
        if (DreamProfiler.eventCancelled(event) != wasCancelled) {
            if (wasCancelled) stat.uncancels++;
            else stat.cancels++;
        }
    }

    void task(final org.bukkit.plugin.Plugin owner, final Object taskClass, final long start, final long dt) {
        final long own = this.own(start, dt);
        this.events.plugin(owner, own);
        task(this.tasks, owner, taskClass).add(own);
    }

    void asyncTask(final org.bukkit.plugin.Plugin owner, final Object taskClass, final long dt, final long cpu) {
        synchronized (this.asyncTasks) {
            final TaskStat stat = task(this.asyncTasks, owner, taskClass);
            stat.add(dt);
            stat.cpuNanos += cpu;
        }
    }

    private static TaskStat task(final Map<Object, Map<Object, TaskStat>> map, final org.bukkit.plugin.Plugin owner, final Object taskClass) {
        return map.computeIfAbsent(owner, k -> new IdentityHashMap<>()).computeIfAbsent(taskClass,
            k -> new TaskStat(owner.getName(), k instanceof Class<?> type ? type.getName().replaceAll("/0x[0-9a-f]+$", "") : "?"));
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
