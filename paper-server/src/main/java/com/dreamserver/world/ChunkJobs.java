package com.dreamserver.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Work on chunks that takes more than one tick: pre-generation and regeneration. Server thread only. */
public final class ChunkJobs {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    /** Time per tick for changing blocks. */
    private static final long BUDGET = 8_000_000L;
    private static final int KEEP_UNDO_CHUNKS = 600;

    /** Original terrain ready to be applied, waiting for the owner's yes. */
    public record Prepared(UUID owner, ServerLevel level, int x, int z, int radius, List<ChunkRegenerator.Image> images, int blocks, int containers, List<String> mostly, boolean entities, long time) {
        public int chunks() {
            return this.images.size();
        }
    }

    private record Undo(ServerLevel level, List<ChunkRegenerator.Image> images) {
    }

    private static final class Running {
        final ServerLevel level;
        final Deque<ChunkRegenerator.Change> changes = new ArrayDeque<>();
        final List<ChunkPos> chunks = new ArrayList<>();
        final List<ChunkRegenerator.Image> entities = new ArrayList<>();
        final @Nullable List<ChunkRegenerator.Image> undo;
        final Consumer<Integer> done;
        int blocks;

        Running(final ServerLevel level, final @Nullable List<ChunkRegenerator.Image> undo, final Consumer<Integer> done) {
            this.level = level;
            this.undo = undo;
            this.done = done;
        }
    }

    private static final List<Prepared> PREPARED = new ArrayList<>();
    private static final Deque<Running> QUEUE = new ArrayDeque<>();
    private static final Deque<Undo> UNDO = new ArrayDeque<>();
    private static boolean broken;

    private ChunkJobs() {
    }

    /** Start of every server tick, also while an empty server sleeps. */
    public static void tick(final MinecraftServer server) {
        if (broken) return;
        try {
            Pregen.tick(server);
            if (!QUEUE.isEmpty()) run();
            Areas.tick();
            BlockStore.tick();
            AreaClock.tick();
            Instances.tick();
        } catch (final RuntimeException ex) { // never stops the server
            broken = true;
            LOGGER.error("Chunk jobs (pre-generation, regeneration) turned off after an error", ex);
        }
    }

    public static void shutdown() {
        Pregen.shutdown();
    }

    private static void run() {
        final Running job = QUEUE.peek();
        final long deadline = System.nanoTime() + BUDGET;
        while (!job.changes.isEmpty()) {
            final ChunkRegenerator.Change change = job.changes.peek();
            if (!change.run(deadline)) return;
            job.blocks += change.changed;
            job.changes.poll();
            if (System.nanoTime() > deadline && !job.changes.isEmpty()) return;
        }
        QUEUE.poll();
        for (final ChunkRegenerator.Image image : job.entities) resetEntities(job.level, image);
        for (final ServerPlayer player : job.level.players()) if (job.chunks.contains(player.chunkPosition())) free(job.level, player);
        if (job.undo != null) remember(job.level, job.undo);
        job.done.accept(job.blocks);
    }

    private static void resetEntities(final ServerLevel level, final ChunkRegenerator.Image image) {
        for (final Entity entity : entities(level, image.pos())) if (!(entity instanceof Player)) entity.discard();
        try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(() -> "regenerated chunk " + image.pos(), LOGGER)) {
            ChunkStatusTasks.postLoadProtoChunk(level, TagValueInput.create(reporter, level.registryAccess(), image.entities()), image.pos());
        }
    }

    static List<Entity> entities(final ServerLevel level, final ChunkPos pos) {
        final AABB box = new AABB(pos.getMinBlockX(), level.getMinY() - 512, pos.getMinBlockZ(), pos.getMinBlockX() + 16, level.getMaxY() + 512, pos.getMinBlockZ() + 16);
        return level.getEntities((Entity) null, box, entity -> entity.chunkPosition().equals(pos));
    }

    /** A player who ended up inside blocks goes to the surface. */
    static void free(final ServerLevel level, final ServerPlayer player) {
        if (player.isSpectator() || level.noCollision(player)) return;
        final BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, player.blockPosition());
        player.teleportTo(player.getX(), top.getY(), player.getZ());
    }

    static void remember(final ServerLevel level, final List<ChunkRegenerator.Image> images) {
        UNDO.push(new Undo(level, images));
        int kept = 0;
        for (final var it = UNDO.iterator(); it.hasNext(); ) {
            kept += it.next().images.size();
            if (kept > KEEP_UNDO_CHUNKS && kept != images.size()) it.remove();
        }
    }

    // ------------------------------------------------------------------ commands

    /** Generates the original terrain on another thread, then calls back on the server thread with what would change. */
    public static void prepare(final UUID owner, final ServerLevel level, final int x, final int z, final int radius, final boolean entities, final Consumer<Prepared> ready, final Consumer<Throwable> failed) {
        Thread.ofPlatform().name("DreamServer-regen").daemon(true).start(() -> {
            final MinecraftServer server = level.getServer();
            try {
                final List<ChunkRegenerator.Image> images = ChunkRegenerator.generate(level, x, z, radius);
                server.execute(() -> {
                    int blocks = 0, containers = 0;
                    final java.util.Map<String, Integer> kinds = new java.util.HashMap<>();
                    for (final ChunkRegenerator.Image image : images) {
                        final int[] difference = ChunkRegenerator.difference(level, image, kinds);
                        blocks += difference[0];
                        containers += difference[1];
                    }
                    final Prepared prepared = new Prepared(owner, level, x, z, radius, images, blocks, containers,
                        kinds.entrySet().stream().sorted(java.util.Map.Entry.<String, Integer>comparingByValue().reversed()).limit(4).map(e -> String.format(java.util.Locale.ROOT, "%,d ", e.getValue()) + e.getKey()).toList(), entities, System.nanoTime());
                    PREPARED.removeIf(p -> p.owner.equals(owner) || System.nanoTime() - p.time > 180_000_000_000L);
                    if (blocks > 0 || entities) PREPARED.add(prepared);
                    ready.accept(prepared);
                });
            } catch (final Throwable ex) {
                LOGGER.error("Could not generate the original terrain around chunk {}, {}", x, z, ex);
                server.execute(() -> failed.accept(ex));
            }
        });
    }

    /** Applies what {@link #prepare} made for this owner less than three minutes ago; null when there is nothing. */
    public static @Nullable Prepared confirm(final UUID owner, final Consumer<Integer> done) {
        final Prepared prepared = PREPARED.stream().filter(p -> p.owner.equals(owner) && System.nanoTime() - p.time <= 180_000_000_000L).findFirst().orElse(null);
        if (prepared == null) return null;
        PREPARED.remove(prepared);
        final List<ChunkRegenerator.Image> before = new ArrayList<>();
        for (final ChunkRegenerator.Image image : prepared.images) before.add(ChunkRegenerator.copy(prepared.level, prepared.level.getChunk(image.pos().x(), image.pos().z())));
        final Running job = new Running(prepared.level, before, done);
        for (final ChunkRegenerator.Image image : prepared.images) {
            job.changes.add(new ChunkRegenerator.Change(prepared.level, image));
            job.chunks.add(image.pos());
            if (prepared.entities) job.entities.add(image);
        }
        QUEUE.add(job);
        return prepared;
    }

    /** Brings back the blocks of the last regeneration; the number of chunks, or 0 when there is none. */
    public static int undo(final Consumer<Integer> done) {
        if (!QUEUE.isEmpty()) return -1;
        final Undo undo = UNDO.poll();
        if (undo == null) return 0;
        final Running job = new Running(undo.level, null, done);
        for (final ChunkRegenerator.Image image : undo.images) {
            job.changes.add(new ChunkRegenerator.Change(undo.level, image));
            job.chunks.add(image.pos());
        }
        QUEUE.add(job);
        return undo.images.size();
    }
}
